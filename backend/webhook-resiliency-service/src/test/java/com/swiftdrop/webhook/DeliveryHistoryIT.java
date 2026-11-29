package com.swiftdrop.webhook;

import com.swiftdrop.contracts.dto.PagedResult;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.domain.repository.DeliveryHistoryRepository;
import com.swiftdrop.webhook.domain.repository.FailedDeliveryRepository;
import com.swiftdrop.webhook.dto.DeliveryHistoryResponse;
import com.swiftdrop.webhook.exception.DeliveryNotFoundException;
import com.swiftdrop.webhook.service.DeliveryQueryService;
import com.swiftdrop.webhook.service.FailedDeliveryService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R6 / Step 12: delivery history and attempts as real SQL on PostgreSQL. No broker and no HTTP. */
@Testcontainers
class DeliveryHistoryIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static DeliveryQueryService service;
    private static FailedDeliveryService failed;

    private static final Instant BASE = Instant.parse("2026-11-29T08:00:00Z");

    private final UUID merchant = UUID.randomUUID();
    private final UUID otherMerchant = UUID.randomUUID();
    private final CallerContext owner = new CallerContext(UUID.randomUUID(), UserRole.MERCHANT, merchant, null);
    private final CallerContext stranger = new CallerContext(UUID.randomUUID(), UserRole.MERCHANT, otherMerchant, null);
    private final CallerContext admin = new CallerContext(UUID.randomUUID(), UserRole.SYSTEM_ADMIN, null, null);

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        var named = new NamedParameterJdbcTemplate(dataSource);
        service = new DeliveryQueryService(new DeliveryHistoryRepository(named));
        failed = new FailedDeliveryService(new FailedDeliveryRepository(named));
    }

    @BeforeEach
    void clear() {
        jdbc.execute("TRUNCATE webhook_delivery_attempts, webhook_deliveries, order_merchant_map, inbound_events, "
                + "webhook_endpoints, dead_letter_webhook_records CASCADE");
    }

    // --- fixtures --------------------------------------------------------------------------------------------------

    private UUID endpoint(UUID merchantId) {
        UUID endpoint = UUID.randomUUID();
        jdbc.update("INSERT INTO webhook_endpoints(endpoint_id, merchant_id, target_url, secret_key) VALUES (?,?,?,?)",
                endpoint, merchantId, "https://shop.example.com/hooks/" + endpoint, "whsec_never_listed");
        return endpoint;
    }

    /** A resolved status event of a new order of {@code merchantId}; returns {eventId, orderId}. */
    private UUID[] event(UUID merchantId, String tracking) {
        UUID event = UUID.randomUUID(), order = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO inbound_events(event_id, event_type, schema_version, correlation_id, order_id, payload,
                    occurred_at, processing_status, merchant_id, resolved_at)
                VALUES (?, 'parcel.status.changed', '1', ?, ?, '{"newPublicStatus":"DELIVERED"}'::jsonb, ?, 'RESOLVED', ?, now())
                """, event, UUID.randomUUID(), order, Timestamp.from(BASE), merchantId);
        jdbc.update("INSERT INTO order_merchant_map(order_id, merchant_id, tracking_number, source_event_id) VALUES (?,?,?,?)",
                order, merchantId, tracking, event);
        return new UUID[] {event, order};
    }

    private UUID delivery(UUID merchantId, UUID endpoint, UUID event, String status, int attempts, int minutesAfterBase) {
        UUID delivery = UUID.randomUUID();
        boolean waiting = status.equals("PENDING") || status.equals("RETRY");
        boolean inFlight = status.equals("IN_FLIGHT");
        jdbc.update("""
                INSERT INTO webhook_deliveries(delivery_id, inbound_event_id, endpoint_id, merchant_id, status,
                    attempt_count, next_attempt_at, lease_owner, lease_expires_at, created_at, updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, delivery, event, endpoint, merchantId, status, attempts,
                waiting ? Timestamp.from(BASE.plus(1, ChronoUnit.DAYS)) : null,
                inFlight ? "worker-secret-host:1234" : null,
                inFlight ? Timestamp.from(BASE.plus(1, ChronoUnit.DAYS)) : null,
                Timestamp.from(BASE.plus(minutesAfterBase, ChronoUnit.MINUTES)),
                Timestamp.from(BASE.plus(minutesAfterBase, ChronoUnit.MINUTES)));
        return delivery;
    }

    private void attempt(UUID delivery, UUID endpoint, UUID merchantId, int number, Integer http, boolean success,
                         String errorClass, String rawError) {
        jdbc.update("""
                INSERT INTO webhook_delivery_attempts(attempt_id, delivery_id, endpoint_id, merchant_id, event_type,
                    http_status_code, attempt_number, is_success, error_class, error_message, response_body, latency_ms,
                    attempted_at)
                VALUES (?, ?, ?, ?, 'parcel.status.changed', ?, ?, ?, ?, ?, ?, 42, ?)
                """, UUID.randomUUID(), delivery, endpoint, merchantId, http, number, success, errorClass, rawError,
                "merchant reply body: internal-token-123", Timestamp.from(BASE.plus(number, ChronoUnit.MINUTES)));
    }

    // --- tests -----------------------------------------------------------------------------------------------------

    @Test
    void listsEveryOwnDeliveryInAnyStateWithItsLatestOutcomeAndNothingSensitive() {
        UUID mine = endpoint(merchant);
        UUID theirs = endpoint(otherMerchant);
        UUID succeeded = delivery(merchant, mine, event(merchant, "SD-OK")[0], "SUCCEEDED", 2, 1);
        attempt(succeeded, mine, merchant, 1, 503, false, "HTTP_SERVER_ERROR", null);
        attempt(succeeded, mine, merchant, 2, 200, true, null, null);
        UUID dead = delivery(merchant, mine, event(merchant, "SD-DEAD")[0], "DEAD", 1, 2);
        attempt(dead, mine, merchant, 1, 410, false, "HTTP_CLIENT_ERROR", null);
        UUID retry = delivery(merchant, mine, event(merchant, "SD-RETRY")[0], "RETRY", 1, 3);
        attempt(retry, mine, merchant, 1, null, false, "TIMEOUT", null);
        UUID pending = delivery(merchant, mine, event(merchant, "SD-NEW")[0], "PENDING", 0, 4);
        UUID inFlight = delivery(merchant, mine, event(merchant, "SD-SENDING")[0], "IN_FLIGHT", 1, 5);
        delivery(otherMerchant, theirs, event(otherMerchant, "SD-THEIRS")[0], "SUCCEEDED", 1, 6);

        PagedResult<DeliveryHistoryResponse> page = service.list(owner, null, null, null, 0, 20);

        assertThat(page.content()).extracting(DeliveryHistoryResponse::deliveryId)
                .containsExactly(inFlight, pending, retry, dead, succeeded); // newest first, only the caller's
        assertThat(page.totalElements()).isEqualTo(5);
        assertThat(page.content().get(4)).satisfies(row -> {
            assertThat(row.status()).isEqualTo(WebhookDeliveryStatus.SUCCEEDED);
            assertThat(row.attempts()).isEqualTo(2);
            assertThat(row.lastHttpStatus()).isEqualTo(200);
            assertThat(row.errorClass()).isNull(); // the latest attempt succeeded; the earlier 503 is in the detail
            assertThat(row.errorMessage()).isNull();
            assertThat(row.nextAttemptAt()).isNull();
            assertThat(row.trackingNumber()).isEqualTo("SD-OK");
            assertThat(row.endpointId()).isEqualTo(mine);
        });
        assertThat(page.content().get(3)).satisfies(row -> {
            assertThat(row.status()).isEqualTo(WebhookDeliveryStatus.DEAD);
            assertThat(row.errorClass()).isEqualTo(AttemptErrorClass.HTTP_CLIENT_ERROR);
            assertThat(row.errorMessage()).isNotBlank();
        });
        assertThat(page.content().get(2)).satisfies(row -> {
            assertThat(row.lastHttpStatus()).isNull();
            assertThat(row.errorClass()).isEqualTo(AttemptErrorClass.TIMEOUT);
            assertThat(row.nextAttemptAt()).isEqualTo(BASE.plus(1, ChronoUnit.DAYS));
        });
        assertThat(page.content().get(1)).satisfies(row -> {
            assertThat(row.status()).isEqualTo(WebhookDeliveryStatus.PENDING);
            assertThat(row.attempts()).isZero();
            assertThat(row.lastHttpStatus()).isNull();
            assertThat(row.errorClass()).isNull();
        });
        assertThat(page.content().getFirst().nextAttemptAt()).isNull(); // IN_FLIGHT: no schedule, no lease data
        assertThat(page.content().toString()).doesNotContain("whsec_").doesNotContain("shop.example.com")
                .doesNotContain("worker-secret-host").doesNotContain("internal-token").doesNotContain("DELIVERED");

        assertThat(service.list(admin, null, null, null, 0, 20).totalElements()).isEqualTo(6);
    }

    @Test
    void theDetailListsEveryAttemptInOrderSanitisedAndWithoutTestPings() {
        UUID mine = endpoint(merchant);
        UUID delivery = delivery(merchant, mine, event(merchant, "SD-3X")[0], "SUCCEEDED", 3, 1);
        attempt(delivery, mine, merchant, 3, 200, true, null, null);
        attempt(delivery, mine, merchant, 1, null, false, null,
                "I/O error on POST request for \"https://shop.example.com/hooks/x\": Connection refused");
        attempt(delivery, mine, merchant, 2, 503, false, "HTTP_SERVER_ERROR", "503 Service Unavailable from POST https://shop.example.com");
        // A test ping to the same endpoint is an attempt without a delivery.
        jdbc.update("""
                INSERT INTO webhook_delivery_attempts(attempt_id, endpoint_id, merchant_id, event_type, payload,
                    http_status_code, attempt_number, is_success)
                VALUES (?, ?, ?, 'webhook.test.ping', '{}', 200, 1, TRUE)
                """, UUID.randomUUID(), mine, merchant);

        var detail = service.get(delivery, owner);

        assertThat(detail.delivery().deliveryId()).isEqualTo(delivery);
        assertThat(detail.delivery().attempts()).isEqualTo(3);
        assertThat(detail.attempts()).extracting(a -> a.attemptNumber()).containsExactly(1, 2, 3);
        assertThat(detail.attempts()).extracting(a -> a.success()).containsExactly(false, false, true);
        assertThat(detail.attempts().get(0).errorClass()).isEqualTo(AttemptErrorClass.CONNECTION_FAILURE);
        assertThat(detail.attempts().get(1).httpStatusCode()).isEqualTo(503);
        assertThat(detail.attempts().get(1).errorClass()).isEqualTo(AttemptErrorClass.HTTP_SERVER_ERROR);
        assertThat(detail.attempts().get(2).errorMessage()).isNull();
        assertThat(detail.attempts()).extracting(a -> a.eventType()).doesNotContain("webhook.test.ping");
        assertThat(detail.toString()).doesNotContain("shop.example.com").doesNotContain("internal-token")
                .doesNotContain("Connection refused");
        // The test ping is not a delivery either.
        assertThat(service.list(owner, null, null, null, 0, 20).totalElements()).isEqualTo(1);
    }

    @Test
    void aDeliveryBeforeItsFirstAttemptHasAnEmptyAttemptList() {
        UUID mine = endpoint(merchant);
        UUID pending = delivery(merchant, mine, event(merchant, "SD-NEW")[0], "PENDING", 0, 1);

        assertThat(service.get(pending, owner).attempts()).isEmpty();
    }

    @Test
    void pagesAreNewestFirstWithoutOverlapAndTheSizeIsBounded() {
        UUID mine = endpoint(merchant);
        List<UUID> created = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            created.add(delivery(merchant, mine, event(merchant, "SD-" + i)[0], "SUCCEEDED", 1, i));
        }
        // Two deliveries created at the same instant are still in a stable order (id breaks the tie).
        UUID tieA = delivery(merchant, mine, event(merchant, "SD-TIE-A")[0], "SUCCEEDED", 1, 10);
        UUID tieB = delivery(merchant, mine, event(merchant, "SD-TIE-B")[0], "SUCCEEDED", 1, 10);

        List<UUID> seen = new ArrayList<>();
        PagedResult<DeliveryHistoryResponse> first = service.list(owner, null, null, null, 0, 3);
        assertThat(first.totalElements()).isEqualTo(7);
        assertThat(first.totalPages()).isEqualTo(3);
        assertThat(first.hasNext()).isTrue();
        assertThat(first.hasPrevious()).isFalse();
        for (int page = 0; page < 3; page++) {
            seen.addAll(service.list(owner, null, null, null, page, 3).content().stream()
                    .map(DeliveryHistoryResponse::deliveryId).toList());
        }
        PagedResult<DeliveryHistoryResponse> last = service.list(owner, null, null, null, 2, 3);
        assertThat(last.content()).hasSize(1);
        assertThat(last.hasNext()).isFalse();
        assertThat(last.hasPrevious()).isTrue();

        assertThat(seen).hasSize(7).doesNotHaveDuplicates();
        assertThat(seen.subList(0, 2)).containsExactlyInAnyOrder(tieA, tieB);
        assertThat(seen.subList(2, 7)).containsExactly(created.get(4), created.get(3), created.get(2), created.get(1),
                created.get(0));
        assertThat(service.list(owner, null, null, null, 0, 3).content()).extracting(DeliveryHistoryResponse::deliveryId)
                .containsExactlyElementsOf(seen.subList(0, 3)); // the same query twice gives the same page

        assertThat(service.list(owner, null, null, null, 0, 0).size()).isEqualTo(1);
        assertThat(service.list(owner, null, null, null, 0, 1_000).size()).isEqualTo(DeliveryQueryService.MAX_PAGE_SIZE);
        assertThat(service.list(owner, null, null, null, -4, 3).page()).isZero();
        assertThat(service.list(owner, null, null, null, 9, 3).content()).isEmpty();
    }

    @Test
    void filtersByStatusEndpointAndOrderStayWithinTheCallersData() {
        UUID first = endpoint(merchant);
        UUID second = endpoint(merchant);
        UUID theirs = endpoint(otherMerchant);
        UUID[] order = event(merchant, "SD-ORDER");
        UUID toFirst = delivery(merchant, first, order[0], "DEAD", 4, 1);
        UUID toSecond = delivery(merchant, second, order[0], "SUCCEEDED", 1, 2);
        UUID otherOrder = delivery(merchant, first, event(merchant, "SD-OTHER")[0], "SUCCEEDED", 1, 3);
        UUID[] theirOrder = event(otherMerchant, "SD-THEIRS");
        delivery(otherMerchant, theirs, theirOrder[0], "DEAD", 4, 4);

        assertThat(ids(service.list(owner, WebhookDeliveryStatus.DEAD, null, null, 0, 20))).containsExactly(toFirst);
        assertThat(ids(service.list(owner, WebhookDeliveryStatus.SUCCEEDED, null, null, 0, 20)))
                .containsExactly(otherOrder, toSecond);
        assertThat(ids(service.list(owner, null, first, null, 0, 20))).containsExactly(otherOrder, toFirst);
        assertThat(ids(service.list(owner, null, null, order[1], 0, 20))).containsExactly(toSecond, toFirst);
        assertThat(ids(service.list(owner, WebhookDeliveryStatus.SUCCEEDED, second, order[1], 0, 20)))
                .containsExactly(toSecond);
        // Naming another merchant's endpoint or order finds nothing; it never widens the scope.
        assertThat(service.list(owner, null, theirs, null, 0, 20).totalElements()).isZero();
        assertThat(service.list(owner, null, null, theirOrder[1], 0, 20).totalElements()).isZero();
        assertThat(service.list(owner, WebhookDeliveryStatus.IN_FLIGHT, null, null, 0, 20).content()).isEmpty();
    }

    @Test
    void anEmptyHistoryIsAnEmptyFirstPage() {
        endpoint(merchant);

        PagedResult<DeliveryHistoryResponse> page = service.list(owner, null, null, null, 0, 20);

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
        assertThat(page.totalPages()).isZero();
        assertThat(page.hasNext()).isFalse();
        assertThat(page.hasPrevious()).isFalse();
    }

    @Test
    void anotherMerchantsDeliveryIsNotFoundAndRolesWithoutAccessAreRefused() {
        UUID mine = endpoint(merchant);
        UUID delivery = delivery(merchant, mine, event(merchant, "SD-MINE")[0], "SUCCEEDED", 1, 1);
        attempt(delivery, mine, merchant, 1, 200, true, null, null);

        assertThatThrownBy(() -> service.get(delivery, stranger)).isInstanceOf(DeliveryNotFoundException.class);
        assertThatThrownBy(() -> service.get(UUID.randomUUID(), owner)).isInstanceOf(DeliveryNotFoundException.class);
        assertThat(service.list(stranger, null, null, null, 0, 20).totalElements()).isZero();
        assertThat(service.get(delivery, admin).attempts()).hasSize(1);

        for (UserRole role : List.of(UserRole.DISPATCHER, UserRole.CUSTOMER, UserRole.COURIER)) {
            var caller = new CallerContext(UUID.randomUUID(), role, null, null);
            assertThatThrownBy(() -> service.list(caller, null, null, null, 0, 20)).as(role.name())
                    .isInstanceOf(ForbiddenException.class);
            assertThatThrownBy(() -> service.get(delivery, caller)).as(role.name())
                    .isInstanceOf(ForbiddenException.class);
        }
        var merchantWithoutIdentity = new CallerContext(UUID.randomUUID(), UserRole.MERCHANT, null, null);
        assertThatThrownBy(() -> service.list(merchantWithoutIdentity, null, null, null, 0, 20))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void aReplayShowsAsItsOwnDeliveryAndFailedDeliveryReplayIsUnchanged() {
        UUID mine = endpoint(merchant);
        UUID original = delivery(merchant, mine, event(merchant, "SD-REPLAY")[0], "DEAD", 4, 1);
        attempt(original, mine, merchant, 4, 503, false, "HTTP_SERVER_ERROR", null);
        // A legacy dead-letter record is old history of another table: it is not a delivery.
        jdbc.update("""
                INSERT INTO dead_letter_webhook_records(dlq_id, endpoint_id, merchant_id, event_type, payload,
                    failure_reason, total_attempts)
                VALUES (?, ?, ?, 'parcel.status.changed', '{}', 'legacy', 3)
                """, UUID.randomUUID(), mine, merchant);

        assertThat(failed.replay(original, owner).replayStatus()).isEqualTo(WebhookDeliveryStatus.PENDING);
        failed.replay(original, owner); // still idempotent

        List<DeliveryHistoryResponse> rows = service.list(owner, null, null, null, 0, 20).content();
        assertThat(rows).hasSize(2);
        DeliveryHistoryResponse replay = rows.stream().filter(r -> r.replayOfDeliveryId() != null).findFirst().orElseThrow();
        DeliveryHistoryResponse originalRow = rows.stream().filter(r -> r.replayOfDeliveryId() == null).findFirst().orElseThrow();
        assertThat(replay.replayOfDeliveryId()).isEqualTo(original);
        assertThat(replay.status()).isEqualTo(WebhookDeliveryStatus.PENDING);
        assertThat(replay.eventId()).isEqualTo(originalRow.eventId());
        assertThat(replay.attempts()).isZero();
        assertThat(originalRow.status()).isEqualTo(WebhookDeliveryStatus.DEAD);
        // The failed list still shows one entry for the original, with its replay's state.
        assertThat(failed.list(owner)).singleElement().satisfies(row -> {
            assertThat(row.deliveryId()).isEqualTo(original);
            assertThat(row.replayStatus()).isEqualTo(WebhookDeliveryStatus.PENDING);
        });
    }

    private static List<UUID> ids(PagedResult<DeliveryHistoryResponse> page) {
        return page.content().stream().map(DeliveryHistoryResponse::deliveryId).toList();
    }
}
