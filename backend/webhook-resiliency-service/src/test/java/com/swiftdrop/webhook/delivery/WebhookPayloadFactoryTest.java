package com.swiftdrop.webhook.delivery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.swiftdrop.webhook.domain.entity.InboundEvent;
import com.swiftdrop.webhook.domain.entity.OrderMerchantMapping;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Step 18: {@code merchantOrderReference} comes from the order ownership row into both payload types. */
class WebhookPayloadFactoryTest {

    /** Every special character the order service allows. */
    private static final String REFERENCE = "A-1._:/#z";
    private static final String TRACKING = "SD-7K2P-Q9XM";
    private static final Instant OCCURRED = Instant.parse("2026-12-05T08:30:00.123456Z");

    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();
    private final WebhookPayloadFactory factory = new WebhookPayloadFactory(mapper);
    private final UUID orderId = UUID.randomUUID();
    private final UUID merchantId = UUID.randomUUID();

    @Test
    void sourceTakesTheReferenceFromTheOwnershipRowNotFromTheStoredEvent() {
        ObjectNode stored = orderCreatedPayload();
        stored.put("externalRef", "STORED-IN-THE-INBOX");
        InboundEvent event = inboundEvent("order.created", stored);

        PayloadSource withReference = PayloadSource.from(event, mapping(REFERENCE));
        assertThat(withReference.merchantOrderReference()).isEqualTo(REFERENCE);
        assertThat(withReference.trackingNumber()).isEqualTo(TRACKING);

        assertThat(PayloadSource.from(event, mapping(null)).merchantOrderReference()).isNull();
    }

    @Test
    void orderCreatedCarriesTheReferenceExactly() throws Exception {
        JsonNode body = body("order.created", orderCreatedPayload(), REFERENCE);

        assertEnvelope(body, "order.created");
        JsonNode data = body.get("data");
        assertThat(fieldNames(data)).containsExactly("orderId", "merchantOrderReference", "trackingNumber", "speed");
        assertThat(data.get("merchantOrderReference").asText()).isEqualTo(REFERENCE);
        assertThat(data.get("orderId").asText()).isEqualTo(orderId.toString());
        assertThat(data.get("trackingNumber").asText()).isEqualTo(TRACKING);
        assertThat(data.get("speed").asText()).isEqualTo("EXPRESS");
    }

    @Test
    void parcelStatusChangedCarriesTheReferenceExactly() throws Exception {
        JsonNode body = body("parcel.status.changed", statusPayload(), REFERENCE);

        assertEnvelope(body, "parcel.status.changed");
        JsonNode data = body.get("data");
        assertThat(fieldNames(data)).containsExactly("orderId", "merchantOrderReference", "trackingNumber", "status",
                "previousStatus", "failureReason");
        assertThat(data.get("merchantOrderReference").asText()).isEqualTo(REFERENCE);
        assertThat(data.get("orderId").asText()).isEqualTo(orderId.toString());
        assertThat(data.get("trackingNumber").asText()).isEqualTo(TRACKING);
        assertThat(data.get("status").asText()).isEqualTo("OUT_FOR_DELIVERY");
        assertThat(data.get("previousStatus").asText()).isEqualTo("IN_TRANSIT");
        assertThat(data.get("failureReason").isNull()).isTrue();
    }

    @Test
    void bothTypesWriteAnExplicitNullWithoutAReference() throws Exception {
        // The inbox copy of order.created may hold externalRef; only the ownership row counts.
        ObjectNode created = orderCreatedPayload();
        created.put("externalRef", "STORED-IN-THE-INBOX");

        for (JsonNode body : List.of(body("order.created", created, null),
                body("parcel.status.changed", statusPayload(), null))) {
            JsonNode data = body.get("data");
            assertThat(data.has("merchantOrderReference")).isTrue();
            assertThat(data.get("merchantOrderReference").isNull()).isTrue();
            assertThat(body.get("apiVersion").asInt()).isEqualTo(1);
        }
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private JsonNode body(String type, ObjectNode stored, String reference) throws Exception {
        return mapper.readTree(factory.buildBytes(PayloadSource.from(inboundEvent(type, stored), mapping(reference))));
    }

    private void assertEnvelope(JsonNode body, String type) {
        assertThat(fieldNames(body)).containsExactly("id", "type", "apiVersion", "occurredAt", "data");
        assertThat(body.get("type").asText()).isEqualTo(type);
        assertThat(body.get("apiVersion").asInt()).isEqualTo(1);
        assertThat(Instant.parse(body.get("occurredAt").asText())).isEqualTo(OCCURRED);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private ObjectNode orderCreatedPayload() {
        return base().put("speed", "EXPRESS");
    }

    private ObjectNode statusPayload() {
        return base().put("previousPublicStatus", "IN_TRANSIT").put("newPublicStatus", "OUT_FOR_DELIVERY");
    }

    private ObjectNode base() {
        return mapper.createObjectNode()
                .put("eventId", UUID.randomUUID().toString())
                .put("correlationId", UUID.randomUUID().toString())
                .put("orderId", orderId.toString())
                .put("trackingNumber", "SD-FROM-THE-EVENT")
                .put("timestamp", OCCURRED.toString());
    }

    /** Entities are written only by ingestion, so the test fills their fields directly. */
    private InboundEvent inboundEvent(String type, ObjectNode payload) {
        InboundEvent event = BeanUtils.instantiateClass(InboundEvent.class);
        ReflectionTestUtils.setField(event, "eventId", UUID.randomUUID());
        ReflectionTestUtils.setField(event, "eventType", type);
        ReflectionTestUtils.setField(event, "orderId", orderId);
        ReflectionTestUtils.setField(event, "merchantId", merchantId);
        ReflectionTestUtils.setField(event, "occurredAt", OCCURRED);
        ReflectionTestUtils.setField(event, "payload", payload);
        return event;
    }

    private OrderMerchantMapping mapping(String reference) {
        OrderMerchantMapping mapping = BeanUtils.instantiateClass(OrderMerchantMapping.class);
        ReflectionTestUtils.setField(mapping, "orderId", orderId);
        ReflectionTestUtils.setField(mapping, "merchantId", merchantId);
        ReflectionTestUtils.setField(mapping, "trackingNumber", TRACKING);
        ReflectionTestUtils.setField(mapping, "merchantOrderRef", reference);
        return mapping;
    }
}
