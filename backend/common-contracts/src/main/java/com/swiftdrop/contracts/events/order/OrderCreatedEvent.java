package com.swiftdrop.contracts.events.order;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.swiftdrop.contracts.enums.OrderSpeed;
import com.swiftdrop.contracts.enums.SriLankanDistrict;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Published when a new customer order is successfully placed.
 * Routing key: {@code order.created}
 *
 * <p>The event intentionally carries districts rather than street addresses so
 * that personally identifiable location data never travels over the event bus.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderCreatedEvent(

        @JsonProperty("eventId")
        UUID eventId,

        @JsonProperty("correlationId")
        UUID correlationId,

        @JsonProperty("orderId")
        UUID orderId,

        @JsonProperty("trackingNumber")
        String trackingNumber,

        @JsonProperty("customerId")
        UUID customerId,

        @JsonProperty("merchantId")
        UUID merchantId,

        @JsonProperty("pickupDistrict")
        SriLankanDistrict pickupDistrict,

        @JsonProperty("deliveryDistrict")
        SriLankanDistrict deliveryDistrict,

        @JsonProperty("speed")
        OrderSpeed speed,

        @JsonProperty("declaredValue")
        BigDecimal declaredValue,

        @JsonProperty("estimatedPrice")
        BigDecimal estimatedPrice,

        @JsonProperty("currency")
        String currency,

        @JsonProperty("timestamp")
        Instant timestamp,

        // Parcel size and weight, for matching it to a courier's vehicle. Null in events published before
        // they were added.
        @JsonProperty("lengthCm")
        BigDecimal lengthCm,

        @JsonProperty("widthCm")
        BigDecimal widthCm,

        @JsonProperty("heightCm")
        BigDecimal heightCm,

        @JsonProperty("actualWeightKg")
        BigDecimal actualWeightKg,

        // The merchant's own order reference, exactly as sent to POST /internal/v1/orders: unique per merchant, at most
        // 128 characters from [A-Za-z0-9._:/#-]. Null for customer orders and in events published before it was added.
        @JsonProperty("externalRef")
        String externalRef

) {
    public OrderCreatedEvent {
        if (eventId == null) eventId = UUID.randomUUID();
        if (correlationId == null) correlationId = UUID.randomUUID();
        if (currency == null) currency = "LKR";
        if (timestamp == null) timestamp = Instant.now();
    }

    /** An event without a merchant reference: a customer order, or a caller written before {@code externalRef}. */
    public OrderCreatedEvent(UUID eventId, UUID correlationId, UUID orderId, String trackingNumber, UUID customerId,
                             UUID merchantId, SriLankanDistrict pickupDistrict, SriLankanDistrict deliveryDistrict,
                             OrderSpeed speed, BigDecimal declaredValue, BigDecimal estimatedPrice, String currency,
                             Instant timestamp, BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                             BigDecimal actualWeightKg) {
        this(eventId, correlationId, orderId, trackingNumber, customerId, merchantId, pickupDistrict, deliveryDistrict,
                speed, declaredValue, estimatedPrice, currency, timestamp, lengthCm, widthCm, heightCm, actualWeightKg,
                null);
    }
}
