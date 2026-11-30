package com.swiftdrop.webhook;

import com.swiftdrop.webhook.delivery.AttemptOutcome;
import com.swiftdrop.webhook.delivery.ClaimedDelivery;
import com.swiftdrop.webhook.delivery.DeliveryAttemptRecorder;
import com.swiftdrop.webhook.delivery.DeliveryMetrics;
import com.swiftdrop.webhook.delivery.DeliveryProperties;
import com.swiftdrop.webhook.delivery.DeliveryRetryPolicy;
import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository.BacklogSnapshot;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Step 16 against real PostgreSQL: attempts are counted once per stored attempt (never for a stale result), and the
 * backlog gauges count exactly what the claim query would take.
 */
@Testcontainers
class DeliveryMetricsIT {

    private static final int MAX_ATTEMPTS = 4;

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static DeliveryJobRepository jobs;
    private static DeliveryProperties properties;

    private SimpleMeterRegistry registry;
    private DeliveryMetrics metrics;
    private DeliveryAttemptRecorder recorder;
    private UUID merchant;

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        jobs = new DeliveryJobRepository(new NamedParameterJdbcTemplate(dataSource));
        properties = new DeliveryProperties(List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10)),
                0.0, Duration.ofMinutes(10), 4, 1, 10, Duration.ofSeconds(2), Duration.ofSeconds(60));
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE webhook_delivery_attempts, webhook_deliveries, order_merchant_map, inbound_events, webhook_endpoints CASCADE");
        registry = new SimpleMeterRegistry();
        DeliveryRetryPolicy policy = new DeliveryRetryPolicy(properties);
        // Refresh interval 0: every read queries, so the test sees the current database state.
        metrics = new DeliveryMetrics(registry, jobs, policy, Duration.ZERO);
        recorder = new DeliveryAttemptRecorder(jobs, policy, properties, metrics);
        merchant = UUID.randomUUID();
    }

    // ---- fixtures --------------------------------------------------------------------------------------------------

    private UUID endpoint(boolean active) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO webhook_endpoints(endpoint_id, merchant_id, target_url, secret_key, is_active) VALUES (?,?,?,?,?)",
                id, merchant, "https://shop.example.com/hook", "whsec_x", active);
        return id;
    }

    private UUID event(UUID order, int secondsAgo, String status) {
        UUID event = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO inbound_events(event_id, event_type, schema_version, correlation_id, order_id, payload,
                    occurred_at, processing_status, merchant_id, resolved_at)
                VALUES (?, 'parcel.status.changed', '1', ?, ?, '{}'::jsonb, now() - make_interval(secs => ?), ?, ?, ?)
                """, event, UUID.randomUUID(), order, secondsAgo, status,
                status.equals("RESOLVED") ? merchant : null, // the inbox constraint: a merchant only when resolved
                status.equals("AWAITING_MERCHANT") ? null : java.sql.Timestamp.from(Instant.now()));
        return event;
    }

    /** A job; {@code dueSecondsAgo} negative means not due yet. */
    private UUID job(UUID endpoint, UUID order, int occurredSecondsAgo, String status, int attempts, int dueSecondsAgo) {
        UUID delivery = UUID.randomUUID();
        UUID event = event(order, occurredSecondsAgo, "RESOLVED");
        boolean scheduled = status.equals("PENDING") || status.equals("RETRY");
        jdbc.update("""
                INSERT INTO webhook_deliveries(delivery_id, inbound_event_id, endpoint_id, merchant_id, status, attempt_count,
                    next_attempt_at, lease_owner, lease_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() - make_interval(secs => ?) END,
                        CASE WHEN ? = 'IN_FLIGHT' THEN 'w' END, CASE WHEN ? = 'IN_FLIGHT' THEN now() + interval '1 minute' END)
                """, delivery, event, endpoint, merchant, status, attempts, scheduled, dueSecondsAgo, status, status);
        return delivery;
    }

    private double attempts(String outcome, String errorClass) {
        var counter = registry.find(DeliveryMetrics.ATTEMPTS).tag("outcome", outcome).tag("errorClass", errorClass).counter();
        return counter == null ? 0 : counter.count();
    }

    private double total() {
        return registry.find(DeliveryMetrics.ATTEMPTS).counters().stream().mapToDouble(c -> c.count()).sum();
    }

    // ---- attempts ----------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("a stored success counts once; the same result again (stale) does not count")
    void storedAttemptCountsOnceStaleNever() {
        UUID delivery = job(endpoint(true), UUID.randomUUID(), 0, "PENDING", 0, 1);
        ClaimedDelivery claim = recorder.claim("w1", 10).getFirst();
        assertThat(claim.deliveryId()).isEqualTo(delivery);

        assertThat(recorder.record(claim, new AttemptOutcome(200, null, false, 33, null), Instant.now()).applied()).isTrue();
        assertThat(recorder.record(claim, new AttemptOutcome(200, null, false, 33, null), Instant.now()).applied()).isFalse();

        assertThat(attempts("succeeded", "none")).isEqualTo(1);
        assertThat(total()).isEqualTo(1);
        assertThat(registry.find(DeliveryMetrics.LATENCY).tag("outcome", "succeeded").timer().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("a lost lease counts once (UNKNOWN, by recovery), and the late real result adds nothing")
    void recoveredAttemptCountsOnceAndTheLateResultNot() {
        UUID delivery = job(endpoint(true), UUID.randomUUID(), 0, "PENDING", 0, 1);
        ClaimedDelivery claim = recorder.claim("w1", 10).getFirst();
        jdbc.update("UPDATE webhook_deliveries SET lease_expires_at = now() - interval '1 second' WHERE delivery_id = ?", delivery);

        assertThat(recorder.recoverExpiredLeases(10)).isEqualTo(1);
        assertThat(recorder.record(claim, new AttemptOutcome(500, AttemptErrorClass.HTTP_SERVER_ERROR, true, 20, null),
                Instant.now()).applied()).isFalse();

        assertThat(attempts("retry", "UNKNOWN")).isEqualTo(1);
        assertThat(total()).isEqualTo(1);
        assertThat(registry.find(DeliveryMetrics.LATENCY).timers()).isEmpty(); // a recovered attempt has no duration
    }

    @Test
    @DisplayName("retryable and permanent failures are counted with their outcome and error class")
    void failuresAreTagged() {
        job(endpoint(true), UUID.randomUUID(), 0, "PENDING", 0, 1);
        job(endpoint(true), UUID.randomUUID(), 0, "PENDING", 0, 1);
        List<ClaimedDelivery> claims = recorder.claim("w1", 10);

        recorder.record(claims.get(0), new AttemptOutcome(503, AttemptErrorClass.HTTP_SERVER_ERROR, true, 10, null), Instant.now());
        recorder.record(claims.get(1), new AttemptOutcome(404, AttemptErrorClass.HTTP_CLIENT_ERROR, false, 10, null), Instant.now());

        assertThat(attempts("retry", "HTTP_SERVER_ERROR")).isEqualTo(1);
        assertThat(attempts("permanent_failure", "HTTP_CLIENT_ERROR")).isEqualTo(1);
        assertThat(total()).isEqualTo(2);
    }

    // ---- gauges ------------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("the due gauge counts exactly what the worker could claim, and the oldest age is in seconds")
    void dueGaugeMatchesTheClaimQuery() {
        UUID active = endpoint(true), paused = endpoint(false);
        UUID fifoOrder = UUID.randomUUID();
        job(active, UUID.randomUUID(), 0, "PENDING", 0, 120);       // due 120 s ago: claimable, the oldest
        job(active, UUID.randomUUID(), 0, "RETRY", 1, 5);           // due: claimable
        job(active, fifoOrder, 50, "PENDING", 0, 3);                // due: claimable, the order's oldest
        job(active, fifoOrder, 10, "PENDING", 0, 60);               // due, but behind the order's older job
        job(active, UUID.randomUUID(), 0, "PENDING", 0, -60);       // not due yet
        job(paused, UUID.randomUUID(), 0, "PENDING", 0, 30);        // paused endpoint
        job(active, UUID.randomUUID(), 0, "RETRY", MAX_ATTEMPTS, 30); // attempt limit reached
        job(active, UUID.randomUUID(), 0, "IN_FLIGHT", 1, 0);       // being sent
        job(active, UUID.randomUUID(), 0, "SUCCEEDED", 1, 0);
        job(active, UUID.randomUUID(), 0, "DEAD", 4, 0);
        job(active, UUID.randomUUID(), 0, "DEAD", 1, 0);
        event(UUID.randomUUID(), 0, "AWAITING_MERCHANT");
        event(UUID.randomUUID(), 0, "AWAITING_MERCHANT");
        event(UUID.randomUUID(), 0, "NO_MERCHANT");

        BacklogSnapshot snapshot = jobs.backlogSnapshot(MAX_ATTEMPTS);

        assertThat(snapshot.due()).isEqualTo(3);
        assertThat(snapshot.oldestDueSeconds()).isBetween(120.0, 180.0);
        assertThat(snapshot.awaitingMerchant()).isEqualTo(2);
        assertThat(snapshot.dead()).isEqualTo(2);
        assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isEqualTo(3);
        assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().value()).isBetween(120.0, 180.0);
        assertThat(registry.get(DeliveryMetrics.AWAITING_MERCHANT).gauge().value()).isEqualTo(2);
        assertThat(registry.get(DeliveryMetrics.DEAD).gauge().value()).isEqualTo(2);

        // Cross-check with the worker's own claim: it takes exactly the counted rows; then nothing is due.
        assertThat(jobs.claimDue("w1", Duration.ofMinutes(1), 100, MAX_ATTEMPTS)).hasSize(3);
        assertThat(jobs.backlogSnapshot(MAX_ATTEMPTS).due()).isZero();
        assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().value()).isZero();
    }

    @Test
    @DisplayName("an empty database gives zeros, not errors")
    void emptyDatabase() {
        assertThat(jobs.backlogSnapshot(MAX_ATTEMPTS)).isEqualTo(new BacklogSnapshot(0, 0, 0, 0));
        assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isZero();
        assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().value()).isZero();
    }
}
