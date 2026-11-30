package com.swiftdrop.webhook.dto;

import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

/**
 * One delivery (job) of one event to one endpoint, in any state. Its attempts are in {@link DeliveryDetailResponse}.
 * Never contains the payload, the target URL, the endpoint's reply, lease data or the signing secret.
 */
@Schema(description = "A webhook delivery: one event sent to one endpoint, with the outcome of its latest attempt.")
public record DeliveryHistoryResponse(
        @Schema(description = "Delivery id, sent as X-SwiftDrop-Delivery-Id")
        UUID deliveryId,

        @Schema(description = "Endpoint it is sent to")
        UUID endpointId,

        @Schema(description = "Event id, sent as X-SwiftDrop-Event-Id; the same in every attempt and replay")
        UUID eventId,

        @Schema(description = "Event type", example = "parcel.status.changed")
        String eventType,

        @Schema(description = "Order the event is about", nullable = true)
        UUID orderId,

        @Schema(description = "Tracking number of that order", nullable = true)
        String trackingNumber,

        @Schema(description = "PENDING (waiting for its first attempt), IN_FLIGHT (being sent), RETRY (waiting for "
                + "the next attempt), SUCCEEDED or DEAD (failed for good)")
        WebhookDeliveryStatus status,

        @Schema(description = "Attempts started so far")
        int attempts,

        @Schema(description = "When the next attempt is due; only for PENDING and RETRY", nullable = true)
        Instant nextAttemptAt,

        @Schema(description = "HTTP status of the latest recorded attempt; null when none was recorded or there was "
                + "no response", nullable = true)
        Integer lastHttpStatus,

        @Schema(description = "Why the latest recorded attempt failed; null when it succeeded or none was recorded",
                nullable = true)
        AttemptErrorClass errorClass,

        @Schema(description = "The same reason as a sentence, from a fixed set", nullable = true)
        String errorMessage,

        @Schema(description = "The failed delivery this one replays; null for an original delivery", nullable = true)
        UUID replayOfDeliveryId,

        @Schema(description = "When the event happened")
        Instant occurredAt,

        @Schema(description = "When the delivery was created")
        Instant createdAt,

        @Schema(description = "When the delivery last changed")
        Instant updatedAt
) {
}
