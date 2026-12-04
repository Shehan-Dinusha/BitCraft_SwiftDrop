package com.swiftdrop.contracts.events.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.contracts.enums.OrderSpeed;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCreatedEventTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsTheMerchantReference() throws Exception {
        OrderCreatedEvent event = mapper.readValue("""
                {"orderId":"%s","trackingNumber":"SD-7K4M-9QX2","externalRef":"SHOP-2026-000123"}
                """.formatted(UUID.randomUUID()), OrderCreatedEvent.class);

        assertThat(event.externalRef()).isEqualTo("SHOP-2026-000123");
    }

    @Test
    void anEventPublishedBeforeTheFieldHasNoReference() throws Exception {
        OrderCreatedEvent event = mapper.readValue("""
                {"orderId":"%s","trackingNumber":"SD-7K4M-9QX2","speed":"STANDARD"}
                """.formatted(UUID.randomUUID()), OrderCreatedEvent.class);

        assertThat(event.externalRef()).isNull();
        assertThat(event.trackingNumber()).isEqualTo("SD-7K4M-9QX2");
    }

    @Test
    void theConstructorWithoutTheReferenceLeavesItNull() {
        OrderCreatedEvent event = new OrderCreatedEvent(null, null, UUID.randomUUID(), "SD-7K4M-9QX2",
                UUID.randomUUID(), null, SriLankanDistrict.COLOMBO, SriLankanDistrict.KANDY, OrderSpeed.STANDARD,
                null, new BigDecimal("650.00"), null, null, null, null, null, null);

        assertThat(event.externalRef()).isNull();
        assertThat(event.eventId()).isNotNull();
        assertThat(event.currency()).isEqualTo("LKR");
    }
}
