package com.swiftdrop.webhook.messaging.decoder;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.swiftdrop.webhook.service.subscription.WebhookEventType;

import java.time.Instant;
import java.util.UUID;

/**
 * A validated inbound event.
 *
 * @param sourceService      AMQP app-id when the producer set one, otherwise {@code null}
 * @param claimedMerchantId  the merchant named by {@code order.created}; always {@code null} for other types
 * @param trackingNumber     producer's tracking number, informational only (not a resolution key)
 * @param merchantOrderReference the merchant's own order reference ({@code externalRef} of {@code order.created}),
 *                           exactly as sent; {@code null} without a merchant claim, when absent or too long, and
 *                           always for other types
 * @param payload            contract fields only, customer identifiers removed; safe to persist
 */
public record DecodedInboundEvent(
        UUID eventId,
        WebhookEventType type,
        String schemaVersion,
        String sourceService,
        UUID correlationId,
        UUID orderId,
        UUID claimedMerchantId,
        String trackingNumber,
        String merchantOrderReference,
        Instant occurredAt,
        ObjectNode payload
) {
}
