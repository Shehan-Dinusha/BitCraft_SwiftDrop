package com.swiftdrop.webhook.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** A delivery and every HTTP attempt made for it, first attempt first. */
@Schema(description = "A webhook delivery with its attempts, first attempt first.")
public record DeliveryDetailResponse(
        @Schema(description = "The delivery")
        DeliveryHistoryResponse delivery,

        @Schema(description = "Its HTTP attempts in order (attempt 1 first); empty before the first attempt")
        List<WebhookDeliveryAttemptResponse> attempts
) {
}
