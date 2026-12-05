package com.swiftdrop.delivery.service;

import com.sun.net.httpserver.HttpServer;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.delivery.domain.entity.ProofOfDelivery;
import com.swiftdrop.delivery.domain.repository.ProofOfDeliveryRepository;
import com.swiftdrop.delivery.exception.PhotoNotAvailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The photo is stored and read back through the real Azure Blob client against a local stand-in for Blob storage.
 * Guards the HTTP client the Azure SDK runs on: with clashing Netty versions this download hung forever.
 */
class BlobPhotoStorageTest {

    /** The public development key of the Azure storage emulator; not a secret. */
    private static final String DEV_KEY =
            "Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==";
    private static final byte[] PHOTO = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    private HttpServer server;
    private String containerUrl;
    private volatile byte[] uploaded;
    private final ProofOfDeliveryRepository repository = mock(ProofOfDeliveryRepository.class);
    private final UUID deliveryId = UUID.randomUUID();
    private final String blobName = UUID.randomUUID() + ".png";
    private final CallerContext dispatcher =
            new CallerContext(UUID.randomUUID(), UserRole.DISPATCHER, null, SriLankanDistrict.COLOMBO);

    @BeforeEach
    void startStorage() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/devstoreaccount1/pod-images", exchange -> {
            if ("PUT".equals(exchange.getRequestMethod())) {
                // Container create, blob upload and blob properties: accept and keep the uploaded bytes.
                byte[] body = exchange.getRequestBody().readAllBytes();
                String query = exchange.getRequestURI().getQuery();
                if (query == null) {
                    uploaded = body;
                }
                exchange.getResponseHeaders().add("ETag", "\"0x2\"");
                exchange.getResponseHeaders().add("Last-Modified", "Sat, 05 Dec 2026 12:00:00 GMT");
                exchange.sendResponseHeaders(query != null && query.contains("comp=properties") ? 200 : 201, -1);
                exchange.close();
                return;
            }
            boolean known = exchange.getRequestURI().getPath().endsWith("/" + blobName);
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.getResponseHeaders().add("x-ms-blob-type", "BlockBlob");
            exchange.getResponseHeaders().add("ETag", "\"0x1\"");
            if (known) {
                exchange.sendResponseHeaders(200, PHOTO.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(PHOTO);
                }
            } else {
                exchange.getResponseHeaders().add("x-ms-error-code", "BlobNotFound");
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        server.start();
        containerUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/devstoreaccount1/pod-images";
    }

    @AfterEach
    void stopStorage() {
        server.stop(0);
    }

    private ProofOfDeliveryStorageService service() {
        String connection = "DefaultEndpointsProtocol=http;AccountName=devstoreaccount1;AccountKey=" + DEV_KEY
                + ";BlobEndpoint=http://127.0.0.1:" + server.getAddress().getPort() + "/devstoreaccount1;";
        return new ProofOfDeliveryStorageService(repository, "/tmp/unused", connection, "pod-images");
    }

    private void proofWithPhoto(String url) {
        ProofOfDelivery pod = new ProofOfDelivery();
        pod.setDeliveryId(deliveryId);
        pod.setPhotoUrl(url);
        pod.setCreatedAt(Instant.now());
        when(repository.findTopByDeliveryIdOrderByCreatedAtDesc(deliveryId)).thenReturn(Optional.of(pod));
    }

    @Test
    @Timeout(30)
    @DisplayName("loadPhoto downloads the photo from Blob storage")
    void downloadsFromBlob() {
        proofWithPhoto(containerUrl + "/" + blobName);

        ProofOfDeliveryStorageService.PodPhoto photo = service().loadPhoto(deliveryId, dispatcher);

        assertThat(photo.bytes()).isEqualTo(PHOTO);
        assertThat(photo.contentType()).isEqualTo("image/png");
    }

    @Test
    @Timeout(30)
    @DisplayName("storeMultipart uploads the photo to Blob storage and keeps its Blob URL")
    void uploadsToBlob() {
        when(repository.save(org.mockito.ArgumentMatchers.any(ProofOfDelivery.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var file = new org.springframework.mock.web.MockMultipartFile("photo", "door.png", "image/png", PHOTO);

        var response = service().storeMultipart(deliveryId, file, "Umar Ali", null);

        assertThat(uploaded).isEqualTo(PHOTO);
        assertThat(response.hasPhoto()).isTrue();
        org.mockito.Mockito.verify(repository).save(org.mockito.ArgumentMatchers.argThat(
                pod -> pod.getPhotoUrl().startsWith(containerUrl + "/") && pod.getPhotoUrl().endsWith(".png")));
    }

    @Test
    @Timeout(30)
    @DisplayName("loadPhoto says the photo is gone when Blob storage no longer has it")
    void missingBlob() {
        proofWithPhoto(containerUrl + "/" + UUID.randomUUID() + ".png");

        assertThatThrownBy(() -> service().loadPhoto(deliveryId, dispatcher))
                .isInstanceOf(PhotoNotAvailableException.class)
                .hasMessageContaining("no longer available");
    }
}
