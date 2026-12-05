package com.swiftdrop.delivery.service;

import com.azure.core.http.HttpClient;
import com.azure.core.http.jdk.httpclient.JdkHttpClientBuilder;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobContainerClientBuilder;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.azure.storage.blob.models.BlobStorageException;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.delivery.domain.entity.ProofOfDelivery;
import com.swiftdrop.delivery.domain.repository.ProofOfDeliveryRepository;
import com.swiftdrop.delivery.dto.ProofOfDeliveryResponse;
import com.swiftdrop.delivery.dto.ProofOfDeliveryUploadRequest;
import com.swiftdrop.delivery.exception.PhotoNotAvailableException;
import com.swiftdrop.delivery.security.CourierHistoryWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class ProofOfDeliveryStorageService {
    private static final Logger log = LoggerFactory.getLogger(ProofOfDeliveryStorageService.class);
    /** The only file names {@link #storeMultipart} writes: a random UUID with .jpg or .png. */
    private static final Pattern STORED_FILE_NAME =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.(jpg|png)");

    private final ProofOfDeliveryRepository repository;
    private final String storageDir;
    private final String azureConnectionString;
    private final String azureContainerName;

    public ProofOfDeliveryStorageService() {
        this(null, "/tmp/swiftdrop/pod", null, "pod-images");
    }

    public ProofOfDeliveryStorageService(ProofOfDeliveryRepository repository) {
        this(repository,
                System.getenv("POD_STORAGE_DIR") != null ? System.getenv("POD_STORAGE_DIR") : "/tmp/swiftdrop/pod",
                System.getenv("AZURE_STORAGE_CONNECTION_STRING"),
                System.getenv("AZURE_STORAGE_CONTAINER_NAME") != null ? System.getenv("AZURE_STORAGE_CONTAINER_NAME") : "pod-images");
    }

    public ProofOfDeliveryStorageService(ProofOfDeliveryRepository repository, String storageDir) {
        this(repository, storageDir, null, "pod-images");
    }

    @Autowired
    public ProofOfDeliveryStorageService(
            ProofOfDeliveryRepository repository,
            @Value("${swiftdrop.delivery.pod-storage-dir:${POD_STORAGE_DIR:/tmp/swiftdrop/pod}}") String storageDir,
            @Value("${azure.storage.connection-string:${AZURE_STORAGE_CONNECTION_STRING:}}") String azureConnectionString,
            @Value("${azure.storage.container-name:${AZURE_STORAGE_CONTAINER_NAME:pod-images}}") String azureContainerName) {
        this.repository = repository;
        this.storageDir = storageDir != null && !storageDir.isBlank() ? storageDir : "/tmp/swiftdrop/pod";
        this.azureConnectionString = azureConnectionString != null ? azureConnectionString.trim() : "";
        this.azureContainerName = azureContainerName != null && !azureContainerName.isBlank() ? azureContainerName.trim() : "pod-images";
    }

    @Transactional
    public ProofOfDeliveryResponse store(UUID deliveryId, ProofOfDeliveryUploadRequest request) {
        validate(request);
        ProofOfDelivery pod = new ProofOfDelivery();
        pod.setDeliveryId(deliveryId);
        pod.setPhotoUrl(request.photoUrl());
        pod.setRecipientSignature(request.recipientSignature());
        markVerified(pod);
        return toResponse(repository.save(pod));
    }

    /**
     * Stores photo evidence and marks it verified: a valid photo plus the recipient's name is the
     * proof of handover, so a successful upload satisfies the DELIVERED guard.
     */
    @Transactional
    public ProofOfDeliveryResponse storeMultipart(UUID deliveryId, MultipartFile photo, String recipientName, String signature) {
        validateMultipart(photo, recipientName);
        ProofOfDelivery pod = new ProofOfDelivery();
        pod.setDeliveryId(deliveryId);
        pod.setRecipientName(recipientName != null ? recipientName.trim() : null);
        pod.setRecipientSignature(signature);
        markVerified(pod);

        String contentType = photo.getContentType();
        String extension = ".jpg";
        if ("image/png".equalsIgnoreCase(contentType)) {
            extension = ".png";
        }

        String fileName = UUID.randomUUID() + extension;

        // 1. Upload to Azure Blob Storage if connection string is configured
        if (azureConfigured()) {
            try {
                BlobContainerClient containerClient = containerClient();

                containerClient.createIfNotExists();

                BlobClient blobClient = containerClient.getBlobClient(fileName);
                BlobHttpHeaders headers = new BlobHttpHeaders()
                        .setContentType(contentType != null ? contentType : "image/jpeg");

                try (InputStream inputStream = photo.getInputStream()) {
                    blobClient.upload(inputStream, photo.getSize(), true);
                    blobClient.setHttpHeaders(headers);
                }

                String blobUrl = blobClient.getBlobUrl();
                log.info("Proof-of-delivery photo successfully uploaded to Azure Blob: {}", blobUrl);
                pod.setPhotoUrl(blobUrl);
                return toResponse(repository.save(pod));
            } catch (RuntimeException | IOException ex) {
                // Graceful degradation: Azure SDK, network and auth failures are all unchecked; any of
                // them falls back to local storage so the courier can still complete the delivery. A file
                // kept in the container is lost when the pod restarts, so its photo can't be shown later.
                log.warn("Azure Blob upload failed, falling back to local filesystem storage "
                        + "(the photo is lost if the pod restarts): {}", ex.getMessage());
            }
        }

        // 2. Fallback to local filesystem storage
        Path directoryPath = Paths.get(storageDir).toAbsolutePath().normalize();
        try {
            Files.createDirectories(directoryPath);
            Path targetPath = directoryPath.resolve(fileName).normalize();

            if (!targetPath.startsWith(directoryPath)) {
                throw new SecurityException("Invalid target file path");
            }

            Files.copy(photo.getInputStream(), targetPath, StandardCopyOption.REPLACE_EXISTING);
            pod.setPhotoUrl(targetPath.toString());
        } catch (IOException ex) {
            throw new RuntimeException("Failed to store proof-of-delivery photo", ex);
        }

        return toResponse(repository.save(pod));
    }

    private void validateMultipart(MultipartFile photo, String recipientName) {
        if (photo == null || photo.isEmpty()) {
            throw new IllegalArgumentException("Proof photo file is required");
        }
        if (photo.getSize() > 5 * 1024 * 1024) {
            throw new IllegalArgumentException("Photo exceeds maximum allowed size of 5 MB");
        }
        String contentType = photo.getContentType();
        if (contentType == null || (!contentType.equalsIgnoreCase("image/jpeg") && !contentType.equalsIgnoreCase("image/png") && !contentType.equalsIgnoreCase("image/jpg"))) {
            throw new IllegalArgumentException("Only JPEG and PNG images are allowed");
        }
        if (recipientName == null || recipientName.isBlank()) {
            throw new IllegalArgumentException("Recipient name is required");
        }
    }

    private void markVerified(ProofOfDelivery pod) {
        Instant now = Instant.now();
        pod.setCreatedAt(now);
        pod.setVerified(true);
        pod.setVerifiedAt(now);
    }

    public boolean isVerified(UUID deliveryId) {
        return repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)
                .map(pod -> pod.isVerified())
                .orElse(false);
    }

    public boolean isVerifiedSince(UUID deliveryId, Instant since) {
        return repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)
                .map(pod -> pod.isVerified() && pod.getVerifiedAt() != null && pod.getVerifiedAt().isAfter(since))
                .orElse(false);
    }

    public ProofOfDeliveryResponse getByDeliveryId(UUID deliveryId) {
        return getByDeliveryId(deliveryId, null);
    }

    /**
     * The latest proof for the delivery, or null when there is none. A courier sees it only for 7 days
     * ({@link CourierHistoryWindow}); the caller's access to the delivery itself is checked before this.
     */
    @Transactional(readOnly = true)
    public ProofOfDeliveryResponse getByDeliveryId(UUID deliveryId, CallerContext caller) {
        return repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)
                .map(pod -> {
                    assertCourierCanStillSee(pod, caller);
                    return toResponse(pod);
                })
                .orElse(null);
    }

    /** A proof-of-delivery photo's bytes and content type. */
    public record PodPhoto(byte[] bytes, String contentType) {
    }

    /**
     * Reads the latest proof's photo from where it was stored: this service's Blob container, or its own
     * local folder. Any other location (e.g. a URL sent to the JSON upload) is never fetched.
     *
     * @throws PhotoNotAvailableException if there is no photo or it can no longer be read
     */
    @Transactional(readOnly = true)
    public PodPhoto loadPhoto(UUID deliveryId, CallerContext caller) {
        ProofOfDelivery pod = repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)
                .orElseThrow(() -> new PhotoNotAvailableException("No proof of delivery was saved for this delivery"));
        assertCourierCanStillSee(pod, caller);
        String location = pod.getPhotoUrl();
        if (isBlank(location)) {
            throw new PhotoNotAvailableException("No photo was saved for this delivery");
        }
        String contentType = location.toLowerCase(Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg";
        byte[] bytes = readFromBlob(location);
        if (bytes == null) {
            bytes = readFromLocalFolder(location);
        }
        return new PodPhoto(bytes, contentType);
    }

    /** The photo's bytes if it lives in our Blob container, else null so the local folder is tried. */
    private byte[] readFromBlob(String location) {
        if (!azureConfigured()) {
            return null;
        }
        BlobContainerClient containerClient = containerClient();
        String prefix = containerClient.getBlobContainerUrl() + "/";
        if (!location.startsWith(prefix)) {
            return null;
        }
        String blobName = location.substring(prefix.length());
        if (!STORED_FILE_NAME.matcher(blobName).matches()) {
            throw new PhotoNotAvailableException("The photo is no longer available");
        }
        try {
            return containerClient.getBlobClient(blobName).downloadContent().toBytes();
        } catch (BlobStorageException ex) {
            if (ex.getStatusCode() == 404) {
                throw new PhotoNotAvailableException("The photo is no longer available");
            }
            log.warn("Could not read proof-of-delivery photo {} from Azure Blob: {}", blobName, ex.getMessage());
            throw new PhotoNotAvailableException("The photo could not be loaded right now. Try again shortly.");
        } catch (RuntimeException ex) {
            log.warn("Could not read proof-of-delivery photo {} from Azure Blob: {}", blobName, ex.getMessage());
            throw new PhotoNotAvailableException("The photo could not be loaded right now. Try again shortly.");
        }
    }

    private byte[] readFromLocalFolder(String location) {
        try {
            Path directory = Paths.get(storageDir).toAbsolutePath().normalize();
            Path file = Paths.get(location).toAbsolutePath().normalize();
            if (!file.startsWith(directory) || !STORED_FILE_NAME.matcher(file.getFileName().toString()).matches()
                    || !Files.isRegularFile(file)) {
                throw new PhotoNotAvailableException("The photo is no longer available");
            }
            return Files.readAllBytes(file);
        } catch (InvalidPathException | IOException ex) {
            throw new PhotoNotAvailableException("The photo is no longer available");
        }
    }

    private static void assertCourierCanStillSee(ProofOfDelivery pod, CallerContext caller) {
        if (caller != null && caller.role() == UserRole.COURIER && pod.getCreatedAt() != null
                && pod.getCreatedAt().isBefore(CourierHistoryWindow.start(Instant.now()))) {
            throw new ForbiddenException("Couriers can see proof of delivery from the last "
                    + CourierHistoryWindow.DAYS + " days. Ask your dispatcher for older ones.");
        }
    }

    private boolean azureConfigured() {
        return azureConnectionString != null && !azureConnectionString.isBlank();
    }

    /**
     * Java's own HTTP client, with timeouts so a slow Blob call fails with a message instead of leaving the
     * photo loading forever. Shared: it holds the connection pool.
     */
    private static final HttpClient BLOB_HTTP = new JdkHttpClientBuilder()
            .connectionTimeout(Duration.ofSeconds(10))
            .responseTimeout(Duration.ofSeconds(20))
            .readTimeout(Duration.ofSeconds(20))
            .build();

    private BlobContainerClient containerClient() {
        return new BlobContainerClientBuilder()
                .httpClient(BLOB_HTTP)
                .connectionString(azureConnectionString)
                .containerName(azureContainerName)
                .buildClient();
    }

    private void validate(ProofOfDeliveryUploadRequest request) {
        if (request == null || isBlank(request.photoUrl()) || isBlank(request.recipientSignature())) {
            throw new IllegalArgumentException("Photo and recipient signature are required");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private ProofOfDeliveryResponse toResponse(ProofOfDelivery pod) {
        return new ProofOfDeliveryResponse(pod.getId(), pod.getDeliveryId(), pod.isVerified(),
                pod.getRecipientName(), pod.getRecipientSignature(), !isBlank(pod.getPhotoUrl()),
                pod.getCreatedAt(), pod.getVerifiedAt());
    }
}
