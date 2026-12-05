package com.swiftdrop.dispatch;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V20 names a shop's unnamed parcels from its newest named one, and touches nothing else. */
@Testcontainers(disabledWithoutDocker = true)
class ShopNamesMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    @DisplayName("Unnamed shop parcels take the newest name; new shops and customers' orders are left alone")
    void namesFromTheShopsOtherParcels() throws SQLException {
        flyway("19").migrate();
        UUID shop = UUID.randomUUID();
        UUID newShop = UUID.randomUUID();
        UUID customer = UUID.randomUUID();
        UUID oldName = parcel(shop, shop, "Lantern Crafts", Instant.parse("2026-11-01T08:00:00Z"));
        parcel(shop, shop, "Southern Lantern Crafts", Instant.parse("2026-12-01T08:00:00Z"));
        UUID unnamed = parcel(shop, shop, null, Instant.parse("2026-12-04T08:00:00Z"));
        UUID newShopParcel = parcel(newShop, newShop, null, Instant.parse("2026-12-04T08:00:00Z"));
        UUID customersOrder = parcel(shop, customer, null, Instant.parse("2026-12-04T08:00:00Z"));

        flyway(null).migrate();

        assertThat(name(unnamed)).isEqualTo("Southern Lantern Crafts");
        assertThat(name(oldName)).as("a name a parcel already has is kept").isEqualTo("Lantern Crafts");
        assertThat(name(newShopParcel)).as("no named parcel to copy from").isNull();
        assertThat(name(customersOrder)).as("a customer's order that names the shop is not the shop's").isNull();
    }

    private UUID parcel(UUID merchantId, UUID customerId, String merchantName, Instant createdAt) throws SQLException {
        UUID orderId = UUID.randomUUID();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO dispatch_assignments (order_id, status, merchant_id, customer_id, merchant_name, created_at) "
                             + "VALUES (?, 'UNASSIGNED', ?, ?, ?, ?)")) {
            statement.setObject(1, orderId);
            statement.setObject(2, merchantId);
            statement.setObject(3, customerId);
            statement.setString(4, merchantName);
            statement.setTimestamp(5, Timestamp.from(createdAt));
            statement.executeUpdate();
        }
        return orderId;
    }

    private String name(UUID orderId) throws SQLException {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT merchant_name FROM dispatch_assignments WHERE order_id = ?")) {
            statement.setObject(1, orderId);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    private Flyway flyway(String target) {
        var configuration = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        return configuration.load();
    }

    private Connection connection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
