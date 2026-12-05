package com.swiftdrop.notification.domain.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "in_app_notifications")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InAppNotification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Owner of a personal notification; null for a team notification. */
    @Column(name = "user_id")
    private UUID userId;

    /** Team inbox (OPERATIONS or MERCHANT:&lt;merchantId&gt;); null for a personal notification. */
    @Column(name = "audience", length = 100)
    private String audience;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "body", nullable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "tracking_number", length = 64)
    private String trackingNumber;

    /** Template code, e.g. {@code PARCEL_DELIVERED}; drives the icon in the inbox. Null for legacy rows. */
    @Column(name = "notification_type", length = 64)
    private String notificationType;

    /** Team rows with the same key are one entry (e.g. one courier visit to a shop); null for a row of its own. */
    @Column(name = "group_key", length = 100)
    private String groupKey;

    /** How many events a grouped entry covers; 1 otherwise. */
    @Column(name = "group_count", nullable = false)
    @Builder.Default
    private int groupCount = 1;

    @Column(name = "read", nullable = false)
    @Builder.Default
    private boolean read = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}

