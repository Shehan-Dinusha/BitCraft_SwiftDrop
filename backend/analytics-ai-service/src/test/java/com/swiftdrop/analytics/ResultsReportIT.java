package com.swiftdrop.analytics;

import com.swiftdrop.analytics.dto.FailureReasonsResponse.FailureCause;
import com.swiftdrop.analytics.service.AnalyticsReportService;
import com.swiftdrop.analytics.service.AnalyticsReportService.CourierResult;
import com.swiftdrop.analytics.service.AnalyticsReportService.DistrictResult;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The district and courier result queries against the real schema. */
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ResultsReportIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    // 20 November in Colombo, 10:00 local time.
    private static final Instant IN_PERIOD = Instant.parse("2026-11-20T04:30:00Z");
    // 21 November 00:30 in Colombo, still the 20th in UTC: outside the period.
    private static final Instant NEXT_DAY = Instant.parse("2026-11-20T19:00:00Z");

    private final UUID nuwan = UUID.randomUUID();
    private final UUID amali = UUID.randomUUID();
    private final UUID idle = UUID.randomUUID();
    private final UUID kandyCourier = UUID.randomUUID();
    private JdbcTemplate jdbc;
    private AnalyticsReportService reports;

    @BeforeAll
    void migrate() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        reports = new AnalyticsReportService(jdbc);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM analytics_order_projection");
        jdbc.update("DELETE FROM analytics_couriers");
        courier(nuwan, "Nuwan Silva", "COLOMBO");
        courier(amali, "Amali Perera", "COLOMBO");
        courier(idle, "Idle Courier", "COLOMBO");
        courier(kandyCourier, "Kandy Courier", "KANDY");
    }

    @Test
    @DisplayName("Orders count for the pickup district, outcomes for the district that ended them; only the period")
    void districtResults() {
        order("COLOMBO", IN_PERIOD, "DELIVERED", "COLOMBO", nuwan, null);
        order("COLOMBO", IN_PERIOD, "DELIVERED", "KANDY", kandyCourier, null);
        order("COLOMBO", IN_PERIOD, "FAILED", "COLOMBO", amali, null);
        order("GALLE", IN_PERIOD, null, null, null, null);
        order("COLOMBO", NEXT_DAY, "DELIVERED", "COLOMBO", nuwan, null);
        order("COLOMBO", IN_PERIOD, "DELIVERED", "COLOMBO", nuwan, "duplicate outcome");

        assertThat(reports.districtResults(DAY, DAY)).extracting(
                DistrictResult::district, DistrictResult::created, r -> r.outcomes().delivered(), r -> r.outcomes().failed())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(SriLankanDistrict.COLOMBO, 4L, 1L, 1L),
                        org.assertj.core.groups.Tuple.tuple(SriLankanDistrict.GALLE, 1L, 0L, 0L),
                        org.assertj.core.groups.Tuple.tuple(SriLankanDistrict.KANDY, 0L, 1L, 0L));
    }

    @Test
    @DisplayName("Courier results: the district's couriers, idle ones too, plus visitors who ended a parcel there")
    void courierResults() {
        order("COLOMBO", IN_PERIOD, "DELIVERED", "COLOMBO", nuwan, null);
        order("COLOMBO", IN_PERIOD, "DELIVERED", "COLOMBO", nuwan, null);
        order("COLOMBO", IN_PERIOD, "FAILED", "COLOMBO", amali, null);
        order("KANDY", IN_PERIOD, "DELIVERED", "COLOMBO", kandyCourier, null);
        order("COLOMBO", IN_PERIOD, "DELIVERED", "KANDY", amali, null);
        order("COLOMBO", NEXT_DAY, "FAILED", "COLOMBO", nuwan, null);

        assertThat(reports.courierResults(DAY, DAY, SriLankanDistrict.COLOMBO)).extracting(
                CourierResult::courierName, r -> r.outcomes().delivered(), r -> r.outcomes().failed())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Nuwan Silva", 2L, 0L),
                        org.assertj.core.groups.Tuple.tuple("Amali Perera", 0L, 1L),
                        org.assertj.core.groups.Tuple.tuple("Kandy Courier", 1L, 0L),
                        org.assertj.core.groups.Tuple.tuple("Idle Courier", 0L, 0L));
        assertThat(reports.courierResults(DAY, DAY, SriLankanDistrict.KANDY)).extracting(CourierResult::courierName)
                .containsExactly("Amali Perera", "Kandy Courier");
    }

    @Test
    @DisplayName("Failure causes: failed outcomes of the period and district, duplicate codes together, most first")
    void failureCauses() {
        failed("COLOMBO", IN_PERIOD, "CUSTOMER_UNAVAILABLE");
        failed("COLOMBO", IN_PERIOD, "RECIPIENT_UNAVAILABLE");
        failed("COLOMBO", IN_PERIOD, "LOST");
        failed("COLOMBO", IN_PERIOD, null);
        failed("KANDY", IN_PERIOD, "WRONG_ADDRESS");
        failed("COLOMBO", NEXT_DAY, "WRONG_ADDRESS");
        order("COLOMBO", IN_PERIOD, "DELIVERED", "COLOMBO", nuwan, null);

        assertThat(reports.failureCauses(DAY, DAY, SriLankanDistrict.COLOMBO)).containsExactly(
                java.util.Map.entry(FailureCause.RECIPIENT_UNAVAILABLE, 2L),
                java.util.Map.entry(FailureCause.LOST_OR_DAMAGED, 1L),
                java.util.Map.entry(FailureCause.NOT_RECORDED, 1L));
        assertThat(reports.failureCauses(DAY, DAY, null)).containsEntry(FailureCause.WRONG_ADDRESS, 1L)
                .containsEntry(FailureCause.RECIPIENT_UNAVAILABLE, 2L).hasSize(4);
    }

    private void failed(String district, Instant at, String reason) {
        jdbc.update("""
                INSERT INTO analytics_order_projection (order_id, created_at, pickup_district, outcome, outcome_at,
                    outcome_district, outcome_reason)
                VALUES (?, ?, ?, 'FAILED', ?, ?, ?)
                """, UUID.randomUUID(), Timestamp.from(at), district, Timestamp.from(at), district, reason);
    }

    private void courier(UUID id, String name, String district) {
        jdbc.update("INSERT INTO analytics_couriers (courier_id, courier_name, last_assignment_at, district) VALUES (?, ?, ?, ?)",
                id, name, Timestamp.from(IN_PERIOD), district);
    }

    private void order(String pickup, Instant at, String outcome, String outcomeDistrict, UUID courier, String conflict) {
        jdbc.update("""
                INSERT INTO analytics_order_projection (order_id, created_at, pickup_district, outcome, outcome_at,
                    outcome_district, outcome_courier_id, conflict_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), Timestamp.from(at), pickup, outcome, outcome == null ? null : Timestamp.from(at),
                outcomeDistrict, courier, conflict);
    }
}
