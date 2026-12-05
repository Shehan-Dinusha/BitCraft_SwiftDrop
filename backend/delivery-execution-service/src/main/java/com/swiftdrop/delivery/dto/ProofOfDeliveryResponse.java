package com.swiftdrop.delivery.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Persisted proof-of-delivery status. The photo itself is served by "
        + "GET /api/v1/deliveries/{deliveryId}/proof-of-delivery/photo.")
public record ProofOfDeliveryResponse(
        @Schema(example = "42") Long id,
        @Schema(example = "b8f2d1df-3d50-4f42-b6a3-6b6b96e5f0ca") UUID deliveryId,
        @Schema(example = "true") boolean verified,
        @Schema(description = "Who received the parcel (or took it back, for a return)", example = "Umar Ali")
        String recipientName,
        @Schema(description = "The courier's optional note", example = "Left with the security guard")
        String note,
        @Schema(description = "Whether a photo was saved for this proof", example = "true") boolean hasPhoto,
        @Schema(example = "2026-10-22T12:00:00Z") Instant createdAt,
        @Schema(example = "2026-10-22T12:02:00Z") Instant verifiedAt
) {
}
