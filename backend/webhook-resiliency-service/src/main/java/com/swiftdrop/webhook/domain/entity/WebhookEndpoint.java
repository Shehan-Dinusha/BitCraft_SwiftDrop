package com.swiftdrop.webhook.domain.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "webhook_endpoints")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WebhookEndpoint {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "endpoint_id", nullable = false, unique = true, updatable = false)
    private UUID endpointId;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(name = "target_url", nullable = false, length = 500)
    private String targetUrl;

    // The signing secret, encrypted (Step 15). The legacy plaintext column secret_key is deliberately not mapped:
    // nothing in the application can read or write a plaintext secret. Use EndpointSecretService.
    @Column(name = "secret_key_id", length = 32)
    private String secretKeyId;

    @Column(name = "secret_nonce")
    private byte[] secretNonce;

    @Column(name = "secret_ciphertext")
    private byte[] secretCiphertext;

    @Column(name = "subscribed_events", nullable = false, length = 255)
    @Builder.Default
    private String subscribedEvents = "parcel.status.changed";

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private boolean active = true;

    @Column(name = "description", length = 150)
    private String description;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    public void prePersist() {
        if (this.endpointId == null) {
            this.endpointId = UUID.randomUUID();
        }
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        if (this.updatedAt == null) {
            this.updatedAt = now;
        }
        if (this.subscribedEvents == null) {
            this.subscribedEvents = "parcel.status.changed";
        }
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }
}
