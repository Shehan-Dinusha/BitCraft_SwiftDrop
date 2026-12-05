package com.swiftdrop.delivery;

import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.delivery.domain.entity.DeliverySession;
import com.swiftdrop.delivery.domain.repository.DeliverySessionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CourierDeliveriesQueryIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private DeliverySessionRepository repository;

    private final UUID courierId = UUID.randomUUID();
    private final Instant startOfDay = Instant.parse("2026-11-22T18:30:00Z");
    private final Instant endOfDay = startOfDay.plus(Duration.ofDays(1));

    @Test
    @DisplayName("Today's list keeps a job still open from an earlier day, and drops one that ended then")
    void keepsOpenJobsFromEarlierDays() {
        Instant daysAgo = startOfDay.minus(Duration.ofDays(3));
        Instant today = startOfDay.plus(Duration.ofHours(2));
        save("SD-OPEN-OLD1", courierId, DeliveryState.ASSIGNED, daysAgo);
        save("SD-DONE-OLD1", courierId, DeliveryState.DELIVERED, daysAgo);
        save("SD-FAIL-OLD1", courierId, DeliveryState.FAILED, daysAgo);
        save("SD-DONE-NEW1", courierId, DeliveryState.DELIVERED, today);
        save("SD-OTHR-NEW1", UUID.randomUUID(), DeliveryState.ASSIGNED, today);

        assertThat(repository.findTodayAndOpenByCourierId(courierId, startOfDay, endOfDay))
                .extracting(DeliverySession::getTrackingNumber)
                .containsExactly("SD-OPEN-OLD1", "SD-DONE-NEW1");
    }

    @Test
    @DisplayName("A district's finished list: delivered or returned that day, from or to the district, newest first")
    void finishedInDistrict() {
        Instant morning = startOfDay.plus(Duration.ofHours(4));
        Instant evening = startOfDay.plus(Duration.ofHours(12));
        finished("SD-FROM-COL1", SriLankanDistrict.COLOMBO, SriLankanDistrict.GAMPAHA, DeliveryState.DELIVERED, morning);
        finished("SD-INTO-COL1", SriLankanDistrict.KANDY, SriLankanDistrict.COLOMBO, DeliveryState.DELIVERED, evening);
        finished("SD-BACK-COL1", SriLankanDistrict.COLOMBO, SriLankanDistrict.GALLE, DeliveryState.RETURNED, startOfDay.plus(Duration.ofHours(8)));
        finished("SD-ELSE-KAN1", SriLankanDistrict.KANDY, SriLankanDistrict.MATARA, DeliveryState.DELIVERED, morning);
        finished("SD-PREV-COL1", SriLankanDistrict.COLOMBO, SriLankanDistrict.COLOMBO, DeliveryState.DELIVERED, startOfDay.minus(Duration.ofHours(1)));
        save("SD-OPEN-COL1", courierId, DeliveryState.OUT_FOR_DELIVERY, morning);

        assertThat(repository.findFinishedInDistrict(SriLankanDistrict.COLOMBO, startOfDay, endOfDay))
                .extracting(DeliverySession::getTrackingNumber)
                .containsExactly("SD-INTO-COL1", "SD-BACK-COL1", "SD-FROM-COL1");
    }

    private void finished(String trackingNumber, SriLankanDistrict from, SriLankanDistrict to, DeliveryState state,
                          Instant at) {
        DeliverySession session = new DeliverySession();
        session.setOrderId(UUID.randomUUID());
        session.setTrackingNumber(trackingNumber);
        session.setCourierId(courierId);
        session.setCurrentState(state);
        session.setPickupDistrict(from);
        session.setDeliveryDistrict(to);
        if (state == DeliveryState.RETURNED) {
            session.setReturnedAt(at);
        } else {
            session.setDeliveredAt(at);
        }
        session.setCreatedAt(at.minus(Duration.ofDays(1)));
        session.setUpdatedAt(at);
        repository.saveAndFlush(session);
    }

    private void save(String trackingNumber, UUID courier, DeliveryState state, Instant at) {
        DeliverySession session = new DeliverySession();
        session.setOrderId(UUID.randomUUID());
        session.setTrackingNumber(trackingNumber);
        session.setCourierId(courier);
        session.setCurrentState(state);
        session.setCreatedAt(at);
        session.setUpdatedAt(at);
        repository.saveAndFlush(session);
    }
}
