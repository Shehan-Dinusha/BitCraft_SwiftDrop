package com.swiftdrop.notification.service;

import com.swiftdrop.notification.domain.entity.InAppNotification;
import com.swiftdrop.notification.domain.repository.InAppNotificationRepository;
import com.swiftdrop.notification.messaging.trigger.TeamNotification;
import org.junit.jupiter.api.BeforeEach;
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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** One merchant inbox entry per courier visit, against real PostgreSQL (migration V17). */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class GroupedTeamNotificationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private InAppNotificationRepository repository;

    private InAppNotificationService service;

    @BeforeEach
    void setUp() {
        service = new InAppNotificationService(repository);
    }

    private static TeamNotification assigned(String audience, String visit, String trackingNumber) {
        return new TeamNotification(audience, "MERCHANT_COURIER_ASSIGNED", "Courier assigned",
                "Dilini will collect parcel " + trackingNumber + ". Please have it packed and ready for pickup.",
                trackingNumber, visit, "Dilini will collect {count} of your parcels. Please have them packed and ready for pickup.");
    }

    @Test
    @DisplayName("A visit's parcels make one entry with a count; another visit or merchant has its own")
    void oneEntryPerVisit() {
        String shop = "MERCHANT:" + UUID.randomUUID();
        String otherShop = "MERCHANT:" + UUID.randomUUID();
        String visit = "courier:" + UUID.randomUUID() + ":" + UUID.randomUUID();

        InAppNotification single = service.saveTeamNotification(assigned(shop, visit, "SD-AAAA-0001"));
        assertThat(single.getBody()).contains("SD-AAAA-0001");
        assertThat(single.getGroupCount()).isEqualTo(1);

        service.saveTeamNotification(assigned(shop, visit, "SD-AAAA-0002"));
        InAppNotification grouped = service.saveTeamNotification(assigned(shop, visit, "SD-AAAA-0003"));
        service.saveTeamNotification(assigned(shop, "courier:x:" + UUID.randomUUID(), "SD-BBBB-0001"));
        service.saveTeamNotification(assigned(otherShop, visit, "SD-CCCC-0001"));

        assertThat(grouped.getId()).isEqualTo(single.getId());
        assertThat(grouped.getGroupCount()).isEqualTo(3);
        assertThat(grouped.getBody()).isEqualTo("Dilini will collect 3 of your parcels. Please have them packed and ready for pickup.");
        assertThat(grouped.getTrackingNumber()).isEqualTo("SD-AAAA-0001");
        List<InAppNotification> shopInbox = repository.findInbox(UUID.randomUUID(), List.of(shop));
        assertThat(shopInbox).hasSize(2);
        assertThat(repository.findInbox(UUID.randomUUID(), List.of(otherShop))).singleElement()
                .satisfies(row -> assertThat(row.getGroupCount()).isEqualTo(1));
    }

    @Test
    @DisplayName("A grouped entry the merchant already read is unread again when a parcel joins it")
    void joiningMakesItUnread() {
        String shop = "MERCHANT:" + UUID.randomUUID();
        String visit = "courier:" + UUID.randomUUID() + ":" + UUID.randomUUID();
        InAppNotification first = service.saveTeamNotification(assigned(shop, visit, "SD-DDDD-0001"));
        first.setRead(true);
        repository.saveAndFlush(first);

        InAppNotification joined = service.saveTeamNotification(assigned(shop, visit, "SD-DDDD-0002"));

        assertThat(joined.isRead()).isFalse();
        assertThat(joined.getGroupCount()).isEqualTo(2);
    }
}
