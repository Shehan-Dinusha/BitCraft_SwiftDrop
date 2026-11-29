package com.swiftdrop.analytics.domain.projection;

import com.swiftdrop.analytics.dto.FailureReasonsResponse.FailureCause;
import com.swiftdrop.analytics.messaging.TelemetryEvent;
import com.swiftdrop.contracts.enums.DeliveryFailureReason;
import com.swiftdrop.contracts.enums.PublicOrderStatus;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.events.delivery.ParcelStatusChangedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderProjectionReducerTest {

    private final OrderProjectionReducer reducer = new OrderProjectionReducer();
    private final UUID order = UUID.randomUUID();
    private final Instant start = Instant.parse("2026-11-20T04:00:00Z");
    private final List<TelemetryEvent> events = new ArrayList<>();

    private void status(int minute, PublicOrderStatus next, DeliveryFailureReason reason) {
        var at = start.plusSeconds(60L * minute);
        events.add(new TelemetryEvent("parcel.status.changed", UUID.randomUUID(), order, UUID.randomUUID(), at,
                new ParcelStatusChangedEvent(UUID.randomUUID(), UUID.randomUUID(), "SD-1", order, null, null, next,
                        null, SriLankanDistrict.COLOMBO, SriLankanDistrict.COLOMBO, reason, at)));
    }

    @Test
    @DisplayName("A return gives the reason of the last failed attempt before it")
    void returnTakesTheLastAttemptsReason() {
        status(1, PublicOrderStatus.OUT_FOR_DELIVERY, null);
        status(2, PublicOrderStatus.DELIVERY_ATTEMPTED, DeliveryFailureReason.CUSTOMER_UNAVAILABLE);
        status(3, PublicOrderStatus.OUT_FOR_DELIVERY, null);
        status(4, PublicOrderStatus.DELIVERY_ATTEMPTED, DeliveryFailureReason.WRONG_ADDRESS);
        status(5, PublicOrderStatus.RETURNING, null);
        // A reason recorded after the outcome changes nothing.
        status(6, PublicOrderStatus.RETURNED_TO_SENDER, DeliveryFailureReason.OTHER);

        var projection = reducer.reduce(order, events);

        assertThat(projection.outcome()).isEqualTo(PublicOrderStatus.FAILED);
        assertThat(projection.outcomeReason()).isEqualTo(DeliveryFailureReason.WRONG_ADDRESS);
    }

    @Test
    @DisplayName("A lost parcel has its own reason; a delivered one has none, even after a failed attempt")
    void lossAndDelivery() {
        status(1, PublicOrderStatus.FAILED, DeliveryFailureReason.LOST);
        assertThat(reducer.reduce(order, events).outcomeReason()).isEqualTo(DeliveryFailureReason.LOST);

        events.clear();
        status(1, PublicOrderStatus.DELIVERY_ATTEMPTED, DeliveryFailureReason.RECIPIENT_UNAVAILABLE);
        status(2, PublicOrderStatus.DELIVERED, null);
        var delivered = reducer.reduce(order, events);
        assertThat(delivered.outcome()).isEqualTo(PublicOrderStatus.DELIVERED);
        assertThat(delivered.outcomeReason()).isNull();
    }

    @Test
    @DisplayName("Duplicate codes become one cause; no reason is reported as not recorded")
    void causes() {
        assertThat(FailureCause.of(DeliveryFailureReason.CUSTOMER_UNAVAILABLE)).isEqualTo(FailureCause.RECIPIENT_UNAVAILABLE);
        assertThat(FailureCause.of(DeliveryFailureReason.INCORRECT_ADDRESS)).isEqualTo(FailureCause.WRONG_ADDRESS);
        assertThat(FailureCause.of(DeliveryFailureReason.RECIPIENT_REJECTED)).isEqualTo(FailureCause.REFUSED);
        assertThat(FailureCause.of(DeliveryFailureReason.DAMAGED_IN_TRANSIT)).isEqualTo(FailureCause.LOST_OR_DAMAGED);
        assertThat(FailureCause.of(DeliveryFailureReason.ADVERSE_WEATHER)).isEqualTo(FailureCause.WEATHER);
        assertThat(FailureCause.of(DeliveryFailureReason.PAYMENT_FAILED)).isEqualTo(FailureCause.OTHER);
        assertThat(FailureCause.of(null)).isEqualTo(FailureCause.NOT_RECORDED);
    }
}
