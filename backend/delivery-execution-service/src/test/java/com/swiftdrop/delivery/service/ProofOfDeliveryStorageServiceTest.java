package com.swiftdrop.delivery.service;

import com.swiftdrop.delivery.domain.entity.ProofOfDelivery;
import com.swiftdrop.delivery.domain.repository.ProofOfDeliveryRepository;
import com.swiftdrop.delivery.dto.ProofOfDeliveryResponse;
import com.swiftdrop.delivery.dto.ProofOfDeliveryUploadRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.delivery.exception.PhotoNotAvailableException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProofOfDeliveryStorageServiceTest {

    @Mock
    private ProofOfDeliveryRepository repository;

    @InjectMocks
    private ProofOfDeliveryStorageService storageService;

    private UUID deliveryId;

    @BeforeEach
    void setUp() {
        deliveryId = UUID.randomUUID();
    }

    @Test
    @DisplayName("Store PoD: persists photo and signature and marks the proof verified")
    void testStorePod_Success() {
        ProofOfDeliveryUploadRequest request = new ProofOfDeliveryUploadRequest(
                "https://storage.swiftdrop.lk/pod/photo1.jpg",
                "base64-encoded-signature"
        );

        when(repository.save(any(ProofOfDelivery.class))).thenAnswer(inv -> {
            ProofOfDelivery p = inv.getArgument(0);
            p.setId(101L);
            return p;
        });

        ProofOfDeliveryResponse response = storageService.store(deliveryId, request);

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(101L);
        assertThat(response.deliveryId()).isEqualTo(deliveryId);
        assertThat(response.verified()).isTrue();
        assertThat(response.verifiedAt()).isNotNull();

        verify(repository).save(argThat(p ->
                p.getDeliveryId().equals(deliveryId)
                        && p.getRecipientSignature().equals("base64-encoded-signature")
                        && p.isVerified()
        ));
    }

    @Test
    @DisplayName("Store PoD: rejects a request without a signature")
    void testStorePod_MissingSignature() {
        ProofOfDeliveryUploadRequest request = new ProofOfDeliveryUploadRequest(
                "https://storage.swiftdrop.lk/pod/photo1.jpg", " ");

        assertThatThrownBy(() -> storageService.store(deliveryId, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("signature");
    }

    @Test
    @DisplayName("isVerified: true once a proof has been stored")
    void testIsVerified_AfterStore() {
        ProofOfDelivery pod = new ProofOfDelivery();
        pod.setDeliveryId(deliveryId);
        pod.setVerified(true);
        when(repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)).thenReturn(Optional.of(pod));

        assertThat(storageService.isVerified(deliveryId)).isTrue();
    }

    @Test
    @DisplayName("Store multipart PoD: writes file to storage directory with UUID filename and stores path in DB")
    void testStoreMultipart_WritesFileSafely(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        ProofOfDeliveryStorageService customStorage = new ProofOfDeliveryStorageService(repository, tempDir.toString());

        org.springframework.mock.web.MockMultipartFile file = new org.springframework.mock.web.MockMultipartFile(
                "photo",
                "malicious../name.jpg",
                "image/jpeg",
                "test-photo-data".getBytes()
        );

        when(repository.save(any(ProofOfDelivery.class))).thenAnswer(inv -> inv.getArgument(0));

        ProofOfDeliveryResponse response = customStorage.storeMultipart(deliveryId, file, "Sunil Perera", "sig-123");

        assertThat(response).isNotNull();
        verify(repository).save(argThat(pod -> {
            assertThat(pod.getRecipientName()).isEqualTo("Sunil Perera");
            assertThat(pod.isVerified()).isTrue();
            assertThat(pod.getVerifiedAt()).isNotNull();
            assertThat(pod.getPhotoUrl()).startsWith(tempDir.toString());
            assertThat(pod.getPhotoUrl()).doesNotContain("malicious");
            assertThat(pod.getPhotoUrl()).endsWith(".jpg");
            assertThat(java.nio.file.Files.exists(java.nio.file.Paths.get(pod.getPhotoUrl()))).isTrue();
            return true;
        }));
    }

    private static final CallerContext COURIER =
            new CallerContext(UUID.randomUUID(), UserRole.COURIER, null, SriLankanDistrict.COLOMBO);
    private static final CallerContext DISPATCHER =
            new CallerContext(UUID.randomUUID(), UserRole.DISPATCHER, null, SriLankanDistrict.COLOMBO);

    private ProofOfDelivery podCreated(Instant createdAt, String photoUrl) {
        ProofOfDelivery pod = new ProofOfDelivery();
        pod.setDeliveryId(deliveryId);
        pod.setRecipientName("Umar Ali");
        pod.setRecipientSignature("Left at the door");
        pod.setPhotoUrl(photoUrl);
        pod.setVerified(true);
        pod.setCreatedAt(createdAt);
        pod.setVerifiedAt(createdAt);
        when(repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)).thenReturn(Optional.of(pod));
        return pod;
    }

    @Test
    @DisplayName("getByDeliveryId: returns who received it, the note and whether a photo exists")
    void testGetReturnsDetails() {
        podCreated(Instant.now(), "/tmp/x.jpg");

        ProofOfDeliveryResponse response = storageService.getByDeliveryId(deliveryId, COURIER);

        assertThat(response.recipientName()).isEqualTo("Umar Ali");
        assertThat(response.note()).isEqualTo("Left at the door");
        assertThat(response.hasPhoto()).isTrue();
    }

    @Test
    @DisplayName("getByDeliveryId: a courier can't see a proof older than 7 days; a dispatcher can")
    void testCourierWindowOnDetails() {
        podCreated(Instant.now().minus(Duration.ofDays(8)), "/tmp/x.jpg");

        assertThatThrownBy(() -> storageService.getByDeliveryId(deliveryId, COURIER))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("last 7 days");
        assertThat(storageService.getByDeliveryId(deliveryId, DISPATCHER)).isNotNull();
    }

    @Test
    @DisplayName("loadPhoto: reads back a photo stored in the local folder")
    void testLoadPhotoFromLocalFolder(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        ProofOfDeliveryStorageService local = new ProofOfDeliveryStorageService(repository, tempDir.toString());
        Path stored = Files.write(tempDir.resolve(UUID.randomUUID() + ".png"), "png-bytes".getBytes());
        podCreated(Instant.now(), stored.toString());

        ProofOfDeliveryStorageService.PodPhoto photo = local.loadPhoto(deliveryId, COURIER);

        assertThat(photo.bytes()).isEqualTo("png-bytes".getBytes());
        assertThat(photo.contentType()).isEqualTo("image/png");
    }

    @Test
    @DisplayName("loadPhoto: a courier can't load a photo older than 7 days")
    void testLoadPhotoCourierWindow(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        ProofOfDeliveryStorageService local = new ProofOfDeliveryStorageService(repository, tempDir.toString());
        Path stored = Files.write(tempDir.resolve(UUID.randomUUID() + ".jpg"), "jpg".getBytes());
        podCreated(Instant.now().minus(Duration.ofDays(8)), stored.toString());

        assertThatThrownBy(() -> local.loadPhoto(deliveryId, COURIER)).isInstanceOf(ForbiddenException.class);
        assertThat(local.loadPhoto(deliveryId, DISPATCHER).bytes()).isEqualTo("jpg".getBytes());
    }

    @Test
    @DisplayName("loadPhoto: never reads outside its folder or fetches an outside URL")
    void testLoadPhotoRefusesOtherLocations(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        Path folder = Files.createDirectory(tempDir.resolve("pod"));
        ProofOfDeliveryStorageService local = new ProofOfDeliveryStorageService(repository, folder.toString());
        Path outside = Files.write(tempDir.resolve(UUID.randomUUID() + ".jpg"), "secret".getBytes());

        podCreated(Instant.now(), outside.toString());
        assertThatThrownBy(() -> local.loadPhoto(deliveryId, DISPATCHER))
                .isInstanceOf(PhotoNotAvailableException.class);

        podCreated(Instant.now(), "https://storage.swiftdrop.lk/pod/photo1.jpg");
        assertThatThrownBy(() -> local.loadPhoto(deliveryId, DISPATCHER))
                .isInstanceOf(PhotoNotAvailableException.class);
    }

    @Test
    @DisplayName("loadPhoto: a file lost with a restarted pod, or no proof at all, is 'not available'")
    void testLoadPhotoMissing(@org.junit.jupiter.api.io.TempDir Path tempDir) {
        ProofOfDeliveryStorageService local = new ProofOfDeliveryStorageService(repository, tempDir.toString());
        podCreated(Instant.now(), tempDir.resolve(UUID.randomUUID() + ".jpg").toString());
        assertThatThrownBy(() -> local.loadPhoto(deliveryId, DISPATCHER))
                .isInstanceOf(PhotoNotAvailableException.class)
                .hasMessageContaining("no longer available");

        when(repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> local.loadPhoto(deliveryId, DISPATCHER))
                .isInstanceOf(PhotoNotAvailableException.class);
    }

    @Test
    @DisplayName("Store multipart PoD: falls back to local storage when Azure connection fails")
    void testStoreMultipart_AzureFallback(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) {
        ProofOfDeliveryStorageService azureStorage = new ProofOfDeliveryStorageService(
                repository,
                tempDir.toString(),
                "DefaultEndpointsProtocol=https;AccountName=test;AccountKey=dummykey==;EndpointSuffix=core.windows.net",
                "pod-images"
        );

        org.springframework.mock.web.MockMultipartFile file = new org.springframework.mock.web.MockMultipartFile(
                "photo",
                "package.png",
                "image/png",
                "sample-png-bytes".getBytes()
        );

        when(repository.save(any(ProofOfDelivery.class))).thenAnswer(inv -> inv.getArgument(0));

        ProofOfDeliveryResponse response = azureStorage.storeMultipart(deliveryId, file, "Kamal Silva", "sig-456");

        assertThat(response).isNotNull();
        verify(repository).save(argThat(pod -> {
            assertThat(pod.getRecipientName()).isEqualTo("Kamal Silva");
            assertThat(pod.getPhotoUrl()).startsWith(tempDir.toString());
            assertThat(pod.getPhotoUrl()).endsWith(".png");
            assertThat(java.nio.file.Files.exists(java.nio.file.Paths.get(pod.getPhotoUrl()))).isTrue();
            return true;
        }));
    }
}
