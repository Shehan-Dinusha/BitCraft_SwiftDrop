package com.swiftdrop.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.webhook.domain.entity.InboundEvent;
import com.swiftdrop.webhook.domain.entity.InboundEventStatus;
import com.swiftdrop.webhook.domain.entity.WebhookDelivery;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.domain.entity.WebhookEndpoint;
import com.swiftdrop.webhook.domain.repository.InboundEventRepository;
import com.swiftdrop.webhook.domain.repository.IngestionJdbcRepository;
import com.swiftdrop.webhook.domain.repository.OrderMerchantMappingRepository;
import com.swiftdrop.webhook.domain.repository.WebhookDeliveryRepository;
import com.swiftdrop.webhook.domain.repository.WebhookEndpointRepository;
import com.swiftdrop.webhook.security.TestKeyrings;
import com.swiftdrop.webhook.service.EndpointSecretService;
import com.swiftdrop.webhook.dto.DeadLetterWebhookResponse;
import com.swiftdrop.webhook.dto.WebhookDeliveryAttemptResponse;
import com.swiftdrop.webhook.service.DlqReplayService;
import com.swiftdrop.webhook.service.WebhookSubscriptionService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 1: schema, constraints and the upgrade of an existing V2 database. Runs against real PostgreSQL because
 * JSONB, ON CONFLICT, partial unique indexes and composite foreign keys are PostgreSQL behaviour.
 * Requires Docker: the build must fail rather than silently skip this evidence.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebhookSchemaMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final UUID LEGACY_MERCHANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID LEGACY_ENDPOINT = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID LEGACY_ATTEMPT = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID LEGACY_DLQ = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID PRE_V6_ORDER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final UUID PRE_V6_ORDER_EVENT = UUID.fromString("66666666-6666-6666-6666-666666666666");

    private ConfigurableApplicationContext context;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private IngestionJdbcRepository ingestion;

    @BeforeAll
    void upgradeExistingV2DatabaseThenStartApplication() {
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .target("2").load().migrate();
        var legacy = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        legacy.update("""
                INSERT INTO webhook_endpoints (endpoint_id, merchant_id, target_url, secret_key, subscribed_events)
                VALUES (?, ?, 'https://legacy.example.com/hook', 'whsec_legacy', 'parcel.status.changed')
                """, LEGACY_ENDPOINT, LEGACY_MERCHANT);
        legacy.update("""
                INSERT INTO webhook_delivery_attempts (attempt_id, endpoint_id, merchant_id, event_type, payload,
                                                       http_status_code, attempt_number, is_success, error_message)
                VALUES (?, ?, ?, 'parcel.status.changed', '{"legacy":true}', 500, 3, false, 'Connection refused')
                """, LEGACY_ATTEMPT, LEGACY_ENDPOINT, LEGACY_MERCHANT);
        legacy.update("""
                INSERT INTO dead_letter_webhook_records (dlq_id, endpoint_id, merchant_id, event_type, payload, failure_reason)
                VALUES (?, ?, ?, 'parcel.status.changed', '{"legacy":true}', 'Connection refused')
                """, LEGACY_DLQ, LEGACY_ENDPOINT, LEGACY_MERCHANT);

        // An order ownership row written before V6 added the merchant reference.
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .target("5").load().migrate();
        legacy.update("""
                INSERT INTO inbound_events (event_id, event_type, schema_version, correlation_id, order_id, payload,
                                            occurred_at, processing_status, merchant_id, resolved_at)
                VALUES (?, 'order.created', '1', ?, ?, '{}'::jsonb, now(), 'RESOLVED', ?, now())
                """, PRE_V6_ORDER_EVENT, UUID.randomUUID(), PRE_V6_ORDER, LEGACY_MERCHANT);
        legacy.update("""
                INSERT INTO order_merchant_map (order_id, merchant_id, tracking_number, source_event_id)
                VALUES (?, ?, 'SD-PRE-V6', ?)
                """, PRE_V6_ORDER, LEGACY_MERCHANT, PRE_V6_ORDER_EVENT);

        // Starting the real application applies V3 through Flyway and then validates every entity mapping.
        context = new SpringApplicationBuilder(WebhookResiliencyApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--webhook.secrets.keyring=" + TestKeyrings.single("v1"),
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN");
        jdbc = context.getBean(JdbcTemplate.class);
        tx = context.getBean(TransactionTemplate.class);
        ingestion = context.getBean(IngestionJdbcRepository.class);
    }

    @AfterAll
    void stop() {
        if (context != null) {
            context.close();
        }
    }

    // --- Upgrade of existing data ---------------------------------------------------------------------------------

    @Test
    void upgradeAppliesV3AndKeepsLegacyHistoryReadableThroughExistingApis() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).startsWith("1", "2", "3");

        List<DeadLetterWebhookResponse> dlq = context.getBean(DlqReplayService.class).listDlqRecords(LEGACY_MERCHANT, false, merchantCaller(LEGACY_MERCHANT));
        assertThat(dlq).singleElement().satisfies(record -> {
            assertThat(record.dlqId()).isEqualTo(LEGACY_DLQ);
            assertThat(record.payload()).isEqualTo("{\"legacy\":true}");
        });

        List<WebhookDeliveryAttemptResponse> attempts =
                context.getBean(WebhookSubscriptionService.class).getDeliveryAttempts(LEGACY_ENDPOINT, merchantCaller(LEGACY_MERCHANT));
        assertThat(attempts).singleElement().satisfies(attempt -> {
            assertThat(attempt.attemptId()).isEqualTo(LEGACY_ATTEMPT);
            assertThat(attempt.attemptNumber()).isEqualTo(3);
        });
        // Legacy attempts are not linked to a delivery job and keep their own payload copy.
        assertThat(jdbc.queryForMap("SELECT delivery_id, payload FROM webhook_delivery_attempts WHERE attempt_id = ?",
                LEGACY_ATTEMPT)).containsEntry("delivery_id", null).containsEntry("payload", "{\"legacy\":true}");
    }

    @Test
    void legacyPlaintextSecretIsEncryptedAtStartupAndStillSigns() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).contains("5");
        var row = jdbc.queryForMap("SELECT secret_key, secret_key_id, secret_nonce, secret_ciphertext "
                + "FROM webhook_endpoints WHERE endpoint_id = ?", LEGACY_ENDPOINT);
        assertThat(row.get("secret_key")).isNull();
        assertThat(row.get("secret_key_id")).isEqualTo("v1");
        assertThat((byte[]) row.get("secret_nonce")).hasSize(12);
        assertThat(new String((byte[]) row.get("secret_ciphertext"), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("whsec_legacy").doesNotContain("legacy");
        // The merchant's existing secret is unchanged: it decrypts to exactly what was stored before.
        WebhookEndpoint legacy = context.getBean(WebhookEndpointRepository.class).findByEndpointId(LEGACY_ENDPOINT).orElseThrow();
        assertThat(context.getBean(EndpointSecretService.class).signingSecret(legacy)).isEqualTo("whsec_legacy");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM webhook_endpoints WHERE secret_key IS NOT NULL", Integer.class))
                .isZero();
    }

    @Test
    void secretColumnsAllowOnlyOneCompleteForm() {
        UUID merchant = UUID.randomUUID();
        String columns = "INSERT INTO webhook_endpoints (endpoint_id, merchant_id, target_url, ";
        // Neither plaintext nor ciphertext.
        assertThatThrownBy(() -> jdbc.update(columns + "description) VALUES (?, ?, 'https://x.example.com/h', 'x')",
                UUID.randomUUID(), merchant)).isInstanceOf(DataIntegrityViolationException.class);
        // Both forms at once.
        assertThatThrownBy(() -> jdbc.update(columns + "secret_key, secret_key_id, secret_nonce, secret_ciphertext) "
                + "VALUES (?, ?, 'https://x.example.com/h', 'whsec_x', 'v1', ?, ?)",
                UUID.randomUUID(), merchant, new byte[12], new byte[32])).isInstanceOf(DataIntegrityViolationException.class);
        // Ciphertext without its key id; a short nonce; a bad key id; a ciphertext no longer than the tag.
        assertThatThrownBy(() -> jdbc.update(columns + "secret_nonce, secret_ciphertext) "
                + "VALUES (?, ?, 'https://x.example.com/h', ?, ?)",
                UUID.randomUUID(), merchant, new byte[12], new byte[32])).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> encryptedRow(columns, merchant, "v1", new byte[11], new byte[32]))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> encryptedRow(columns, merchant, "V 1", new byte[12], new byte[32]))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> encryptedRow(columns, merchant, "v1", new byte[12], new byte[16]))
                .isInstanceOf(DataIntegrityViolationException.class);
        // A complete encrypted row is accepted.
        assertThat(encryptedRow(columns, merchant, "v1", new byte[12], new byte[32])).isEqualTo(1);
        jdbc.update("DELETE FROM webhook_endpoints WHERE merchant_id = ?", merchant);
    }

    private int encryptedRow(String columns, UUID merchant, String keyId, byte[] nonce, byte[] ciphertext) {
        return jdbc.update(columns + "secret_key_id, secret_nonce, secret_ciphertext) "
                + "VALUES (?, ?, 'https://x.example.com/h', ?, ?, ?)", UUID.randomUUID(), merchant, keyId, nonce, ciphertext);
    }

    @Test
    void placeholderEndpointDefaultsWereRemoved() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO webhook_endpoints (endpoint_id) VALUES (?)", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // --- Inbox -----------------------------------------------------------------------------------------------------

    @Test
    void sourceEventIdIsUniqueAndConflictSafeInsertReportsDuplicates() {
        UUID eventId = UUID.randomUUID();
        assertThat(insertEvent(eventId, UUID.randomUUID(), "{\"a\":1}")).isTrue();
        assertThat(insertEvent(eventId, UUID.randomUUID(), "{\"a\":2}")).isFalse();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO inbound_events (event_id, event_type, schema_version, correlation_id, payload, occurred_at,
                                            processing_status)
                VALUES (?, 'order.created', '1', ?, '{}'::jsonb, now(), 'AWAITING_MERCHANT')
                """, eventId, UUID.randomUUID())).isInstanceOf(DuplicateKeyException.class);
        assertThat(jdbc.queryForObject("SELECT payload->>'a' FROM inbound_events WHERE event_id = ?", String.class, eventId))
                .isEqualTo("1");
    }

    @Test
    void jsonbPayloadRoundTripsThroughTheEntityAndIsQueryable() throws Exception {
        UUID eventId = UUID.randomUUID();
        String json = "{\"orderId\":\"o-1\",\"newPublicStatus\":\"DELIVERED\",\"nested\":{\"n\":[1,2,3]}}";
        insertEvent(eventId, UUID.randomUUID(), json);

        InboundEvent stored = context.getBean(InboundEventRepository.class).findById(eventId).orElseThrow();
        assertThat(stored.getPayload()).isEqualTo(new ObjectMapper().readTree(json));
        assertThat(stored.getProcessingStatus()).isEqualTo(InboundEventStatus.AWAITING_MERCHANT);
        assertThat(jdbc.queryForObject("SELECT pg_typeof(payload)::text FROM inbound_events WHERE event_id = ?",
                String.class, eventId)).isEqualTo("jsonb");
        assertThat(jdbc.queryForObject("SELECT payload #>> '{nested,n,2}' FROM inbound_events WHERE event_id = ?",
                String.class, eventId)).isEqualTo("3");
    }

    @Test
    void inboxRejectsNonObjectPayloadAndInconsistentResolution() {
        assertThatThrownBy(() -> insertEvent(UUID.randomUUID(), UUID.randomUUID(), "[1,2]"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO inbound_events (event_id, event_type, schema_version, correlation_id, payload, occurred_at,
                                            processing_status, resolved_at)
                VALUES (?, 'order.created', '1', ?, '{}'::jsonb, now(), 'RESOLVED', now())
                """, UUID.randomUUID(), UUID.randomUUID()))
                .as("RESOLVED requires a merchant").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO inbound_events (event_id, event_type, schema_version, correlation_id, payload, occurred_at,
                                            processing_status)
                VALUES (?, 'order.created', '1', ?, '{}'::jsonb, now(), 'SOMETHING_ELSE')
                """, UUID.randomUUID(), UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
    }

    // --- Order ownership -------------------------------------------------------------------------------------------

    @Test
    void orderIdIsUniqueAndOneMerchantOwnsManyOrders() {
        UUID merchant = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            UUID e1 = UUID.randomUUID();
            UUID e2 = UUID.randomUUID();
            insertEvent(e1, first, "{}");
            insertEvent(e2, second, "{}");
            ingestion.insertOrderOwnershipIfAbsent(first, merchant, "SD-1", "SHOP-1", e1);
            ingestion.insertOrderOwnershipIfAbsent(second, merchant, "SD-2", null, e2);
            // Second claim on the same order is ignored by the conflict-safe insert...
            ingestion.insertOrderOwnershipIfAbsent(first, UUID.randomUUID(), "SD-X", "SHOP-X", e2);
        });
        assertThat(context.getBean(OrderMerchantMappingRepository.class).findByMerchantId(merchant)).hasSize(2);
        assertThat(context.getBean(OrderMerchantMappingRepository.class).findById(first).orElseThrow().getMerchantId())
                .isEqualTo(merchant);
        assertThat(context.getBean(OrderMerchantMappingRepository.class).findById(first).orElseThrow().getMerchantOrderRef())
                .isEqualTo("SHOP-1");
        assertThat(context.getBean(OrderMerchantMappingRepository.class).findById(second).orElseThrow().getMerchantOrderRef())
                .isNull();
        // ...and rejected by the primary key when inserted directly.
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO order_merchant_map (order_id, merchant_id, source_event_id) SELECT ?, ?, event_id FROM inbound_events LIMIT 1",
                first, UUID.randomUUID())).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void v6AddsANullableMerchantReferenceAndLeavesExistingOwnershipRowsWithout() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).contains("6");
        var column = jdbc.queryForMap("""
                SELECT data_type, character_maximum_length, is_nullable, column_default
                FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = 'order_merchant_map'
                  AND column_name = 'merchant_order_ref'
                """);
        assertThat(column).containsEntry("data_type", "character varying")
                .containsEntry("character_maximum_length", 128)
                .containsEntry("is_nullable", "YES")
                .containsEntry("column_default", null);
        // No index covers it, so no unique constraint either (PostgreSQL backs every unique constraint by an index).
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM pg_index i
                JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                WHERE i.indrelid = 'order_merchant_map'::regclass AND a.attname = 'merchant_order_ref'
                """, Integer.class)).isZero();

        // The row written before V6 is intact and has no reference.
        var preV6 = context.getBean(OrderMerchantMappingRepository.class).findById(PRE_V6_ORDER).orElseThrow();
        assertThat(preV6.getMerchantId()).isEqualTo(LEGACY_MERCHANT);
        assertThat(preV6.getTrackingNumber()).isEqualTo("SD-PRE-V6");
        assertThat(preV6.getSourceEventId()).isEqualTo(PRE_V6_ORDER_EVENT);
        assertThat(preV6.getMerchantOrderRef()).isNull();
    }

    @Test
    void merchantReferenceHoldsUpTo128CharactersAndMayRepeat() {
        UUID merchant = UUID.randomUUID();
        String longest = "A-1._:/#z".repeat(14) + "x".repeat(2);
        assertThat(longest).hasSize(128);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String insert = """
                INSERT INTO order_merchant_map (order_id, merchant_id, merchant_order_ref, source_event_id)
                VALUES (?, ?, ?, ?)
                """;
        UUID e1 = UUID.randomUUID();
        UUID e2 = UUID.randomUUID();
        insertEvent(e1, first, "{}");
        insertEvent(e2, second, "{}");
        jdbc.update(insert, first, merchant, longest, e1);
        // Not unique here: two orders of one merchant may carry the same reference (see V6).
        jdbc.update(insert, second, merchant, longest, e2);

        var mappings = context.getBean(OrderMerchantMappingRepository.class);
        assertThat(mappings.findById(first).orElseThrow().getMerchantOrderRef()).isEqualTo(longest);
        assertThat(mappings.findById(second).orElseThrow().getMerchantOrderRef()).isEqualTo(longest);

        UUID e3 = UUID.randomUUID();
        insertEvent(e3, UUID.randomUUID(), "{}");
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), merchant, longest + "x", e3))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // --- Deliveries ------------------------------------------------------------------------------------------------

    @Test
    void oneOriginalDeliveryPerEventAndEndpointWhileReplaysRemainPossible() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant);
        UUID eventId = resolvedEvent(merchant);
        UUID first = UUID.randomUUID();

        Boolean created = tx.execute(s -> ingestion.insertDeliveryIfAbsent(first, eventId, endpoint.getEndpointId(), merchant));
        Boolean duplicate = tx.execute(s -> ingestion.insertDeliveryIfAbsent(UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant));
        assertThat(created).isTrue();
        assertThat(duplicate).isFalse();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO webhook_deliveries (delivery_id, inbound_event_id, endpoint_id, merchant_id, next_attempt_at)
                VALUES (?, ?, ?, ?, now())
                """, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant)).isInstanceOf(DuplicateKeyException.class);

        // A replay is a new job pointing at the original.
        jdbc.update("""
                INSERT INTO webhook_deliveries (delivery_id, inbound_event_id, endpoint_id, merchant_id, next_attempt_at,
                                                replay_of_delivery_id)
                VALUES (?, ?, ?, ?, now(), ?)
                """, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant, first);

        List<WebhookDelivery> deliveries = context.getBean(WebhookDeliveryRepository.class).findByInboundEventEventId(eventId);
        assertThat(deliveries).hasSize(2);
        WebhookDelivery original = deliveries.stream().filter(d -> d.getDeliveryId().equals(first)).findFirst().orElseThrow();
        assertThat(original.getStatus()).isEqualTo(WebhookDeliveryStatus.PENDING);
        assertThat(original.getAttemptCount()).isZero();
        assertThat(original.getNextAttemptAt()).isNotNull();
        assertThat(original.getVersion()).isZero();
        assertThat(original.getReplayOfDeliveryId()).isNull();
    }

    @Test
    void databaseRejectsDeliveriesThatCrossMerchants() {
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();
        WebhookEndpoint endpointB = endpoint(merchantB);
        UUID eventOfA = resolvedEvent(merchantA);

        // Delivery claims merchant A but targets merchant B's endpoint.
        assertThatThrownBy(() -> tx.execute(s -> ingestion.insertDeliveryIfAbsent(
                UUID.randomUUID(), eventOfA, endpointB.getEndpointId(), merchantA)))
                .isInstanceOf(DataIntegrityViolationException.class);
        // Delivery claims merchant B (matching the endpoint) for an event resolved to merchant A.
        assertThatThrownBy(() -> tx.execute(s -> ingestion.insertDeliveryIfAbsent(
                UUID.randomUUID(), eventOfA, endpointB.getEndpointId(), merchantB)))
                .isInstanceOf(DataIntegrityViolationException.class);
        // An unresolved event cannot have deliveries at all.
        UUID unresolved = UUID.randomUUID();
        insertEvent(unresolved, UUID.randomUUID(), "{}");
        assertThatThrownBy(() -> tx.execute(s -> ingestion.insertDeliveryIfAbsent(
                UUID.randomUUID(), unresolved, endpointB.getEndpointId(), merchantB)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deliveryStateConstraintsHold() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant);
        UUID eventId = resolvedEvent(merchant);
        String insert = """
                INSERT INTO webhook_deliveries (delivery_id, inbound_event_id, endpoint_id, merchant_id, status,
                                                next_attempt_at, lease_owner, lease_expires_at, attempt_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        Object now = java.sql.Timestamp.from(Instant.now());
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant,
                "IN_FLIGHT", now, null, null, 0)).as("IN_FLIGHT needs a lease").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant,
                "SUCCEEDED", null, "worker-1", now, 1)).as("lease only while IN_FLIGHT").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant,
                "RETRY", null, null, null, 1)).as("RETRY needs a schedule").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant,
                "LOST", now, null, null, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), eventId, endpoint.getEndpointId(), merchant,
                "PENDING", now, null, null, -1)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void jobAttemptsReferenceTheirDeliveryWithoutCopyingThePayload() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant);
        UUID eventId = resolvedEvent(merchant);
        UUID deliveryId = UUID.randomUUID();
        tx.executeWithoutResult(s -> ingestion.insertDeliveryIfAbsent(deliveryId, eventId, endpoint.getEndpointId(), merchant));
        String insert = """
                INSERT INTO webhook_delivery_attempts (attempt_id, delivery_id, endpoint_id, merchant_id, event_type,
                                                       payload, attempt_number, error_class, latency_ms)
                VALUES (?, ?, ?, ?, 'parcel.status.changed', ?, ?, ?, ?)
                """;
        jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant, null, 1, "TIMEOUT", 10_000);

        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant,
                null, 1, null, 5)).as("attempt number unique per delivery").isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant,
                "{}", 2, null, 5)).as("no payload copy on job attempts").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), null, endpoint.getEndpointId(), merchant,
                null, 1, null, 5)).as("legacy shape needs its payload").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant,
                null, 3, "TEAPOT", 5)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant,
                null, 4, null, -1)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), deliveryId, endpoint.getEndpointId(), merchant,
                null, 0, null, 1)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void endpointWithDeliveryHistoryCannotBeHardDeletedButOthersCan() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint used = endpoint(merchant);
        WebhookEndpoint unused = endpoint(merchant);
        UUID eventId = resolvedEvent(merchant);
        tx.executeWithoutResult(s -> ingestion.insertDeliveryIfAbsent(UUID.randomUUID(), eventId, used.getEndpointId(), merchant));

        var subscriptions = context.getBean(WebhookSubscriptionService.class);
        assertThatThrownBy(() -> subscriptions.deleteEndpoint(used.getEndpointId(), merchantCaller(merchant)))
                .isInstanceOf(DataIntegrityViolationException.class);
        subscriptions.deleteEndpoint(unused.getEndpointId(), merchantCaller(merchant));
        var endpoints = context.getBean(WebhookEndpointRepository.class);
        assertThat(endpoints.findByEndpointId(used.getEndpointId())).isPresent();
        assertThat(endpoints.findByEndpointId(unused.getEndpointId())).isEmpty();
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private static com.swiftdrop.contracts.security.CallerContext merchantCaller(UUID merchantId) {
        return new com.swiftdrop.contracts.security.CallerContext(UUID.randomUUID(),
                com.swiftdrop.contracts.enums.UserRole.MERCHANT, merchantId, null);
    }

    private boolean insertEvent(UUID eventId, UUID orderId, String payload) {
        return Boolean.TRUE.equals(tx.execute(s -> ingestion.insertInboundEventIfAbsent(eventId,
                "parcel.status.changed", "1", null, UUID.randomUUID(), orderId, payload, Instant.now())));
    }

    private UUID resolvedEvent(UUID merchant) {
        UUID eventId = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            ingestion.insertInboundEventIfAbsent(eventId, "parcel.status.changed", "1", null, UUID.randomUUID(),
                    UUID.randomUUID(), "{}", Instant.now());
            ingestion.markResolved(eventId, merchant);
        });
        return eventId;
    }

    private WebhookEndpoint endpoint(UUID merchant) {
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId(UUID.randomUUID())
                .merchantId(merchant)
                .targetUrl("https://merchant.example.com/hook")
                .subscribedEvents("parcel.status.changed")
                .build();
        context.getBean(EndpointSecretService.class).seal(endpoint, "whsec_test");
        return context.getBean(WebhookEndpointRepository.class).save(endpoint);
    }
}
