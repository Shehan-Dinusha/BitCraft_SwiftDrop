package com.swiftdrop.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rabbitmq.client.GetResponse;
import com.swiftdrop.contracts.enums.DeliveryState;
import com.swiftdrop.contracts.enums.InternalQueueStatus;
import com.swiftdrop.contracts.enums.OrderSpeed;
import com.swiftdrop.contracts.enums.PublicOrderStatus;
import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.events.EventRoutingKeys;
import com.swiftdrop.contracts.events.delivery.ParcelStatusChangedEvent;
import com.swiftdrop.contracts.events.order.OrderCancelledEvent;
import com.swiftdrop.contracts.events.order.OrderCreatedEvent;
import com.swiftdrop.webhook.config.RabbitMQConfig;
import com.swiftdrop.webhook.delivery.ClaimedDelivery;
import com.swiftdrop.webhook.delivery.PayloadSource;
import com.swiftdrop.webhook.delivery.WebhookPayloadFactory;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository;
import com.swiftdrop.webhook.domain.repository.InboundEventRepository;
import com.swiftdrop.webhook.domain.repository.OrderMerchantMappingRepository;
import com.swiftdrop.webhook.domain.entity.WebhookEndpoint;
import com.swiftdrop.webhook.domain.repository.WebhookEndpointRepository;
import com.swiftdrop.webhook.security.TestKeyrings;
import com.swiftdrop.webhook.service.EndpointSecretService;
import com.swiftdrop.webhook.messaging.consumer.InboundEventConsumer;
import com.swiftdrop.webhook.messaging.decoder.DecodedInboundEvent;
import com.swiftdrop.webhook.messaging.decoder.InboundEventDecoder;
import com.swiftdrop.webhook.service.ingestion.InboundEventIngestionService;
import com.swiftdrop.webhook.service.ingestion.IngestionResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.support.DefaultMessagePropertiesConverter;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Phase 2: ingestion through a real RabbitMQ broker (loaded from the repository's {@code definitions.json}, so
 * Java/broker declaration parity is exercised) into real PostgreSQL. Requires Docker.
 *
 * <p>The listener runs with one consumer so that a "barrier" event published last proves every earlier message
 * on the queue was consumed.</p>
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebhookIngestionIT {

    private static final String STATUS = "parcel.status.changed";
    private static final String CREATED = "order.created";
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("../../infra/local/rabbitmq/definitions.json").toAbsolutePath()),
                    "/etc/rabbitmq/definitions.json")
            .withCopyToContainer(Transferable.of("""
                    loopback_users.guest = false
                    management.load_definitions = /etc/rabbitmq/definitions.json
                    """), "/etc/rabbitmq/rabbitmq.conf");

    private ConfigurableApplicationContext context;
    private JdbcTemplate jdbc;
    private ObjectMapper mapper;
    private RabbitTemplate template;
    private RabbitAdmin admin;
    private WebhookEndpointRepository endpoints;

    @BeforeAll
    void start() throws Exception {
        // Importing definitions suppresses the default guest user.
        assertThat(rabbit.execInContainer("rabbitmqctl", "add_user", "webhook-it", "webhook-it").getExitCode()).isZero();
        assertThat(rabbit.execInContainer("rabbitmqctl", "set_permissions", "-p", "/",
                "webhook-it", ".*", ".*", ".*").getExitCode()).isZero();
        context = new SpringApplicationBuilder(WebhookResiliencyApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.rabbitmq.host=" + rabbit.getHost(),
                "--spring.rabbitmq.port=" + rabbit.getAmqpPort(),
                "--spring.rabbitmq.username=webhook-it",
                "--spring.rabbitmq.password=webhook-it",
                "--spring.rabbitmq.listener.simple.concurrency=1",
                "--spring.rabbitmq.listener.simple.max-concurrency=1",
                "--webhook.ingestion.retry.initial-interval=200ms",
                "--webhook.ingestion.retry.max-interval=1s",
                // This test looks at the jobs; sending them is WebhookDeliveryFlowIT.
                "--webhook.delivery.worker-enabled=false",
                "--webhook.secrets.keyring=" + TestKeyrings.single("v1"),
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN");
        jdbc = context.getBean(JdbcTemplate.class);
        mapper = context.getBean(ObjectMapper.class);
        template = context.getBean(RabbitTemplate.class);
        admin = new RabbitAdmin(template.getConnectionFactory());
        endpoints = context.getBean(WebhookEndpointRepository.class);
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(admin.getQueueInfo(RabbitMQConfig.WEBHOOK_EVENTS_QUEUE).getConsumerCount()).isPositive());
    }

    @AfterAll
    void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void reset() {
        var listener = listener();
        listener.stop();
        admin.purgeQueue(RabbitMQConfig.WEBHOOK_EVENTS_QUEUE, false);
        admin.purgeQueue(RabbitMQConfig.DLQ_WEBHOOK_EVENTS_QUEUE, false);
        jdbc.execute("DROP TRIGGER IF EXISTS fail_delivery_insert ON webhook_deliveries");
        jdbc.execute("DROP FUNCTION IF EXISTS test_delivery_failure()");
        jdbc.execute("DROP SEQUENCE IF EXISTS test_delivery_attempts");
        jdbc.execute("TRUNCATE webhook_delivery_attempts, webhook_deliveries, order_merchant_map, inbound_events, "
                + "webhook_endpoints RESTART IDENTITY");
        listener.start();
    }

    // --- Topology ------------------------------------------------------------------------------------------------

    @Test
    void javaDeclarationsMatchBrokerDefinitionsAndBindTheIntendedEvents() throws Exception {
        String queues = rabbit.execInContainer("rabbitmqctl", "list_queues", "-q", "name", "type", "arguments").getStdout();
        assertThat(queues.lines().filter(l -> l.startsWith(RabbitMQConfig.WEBHOOK_EVENTS_QUEUE + "\t")).findFirst().orElseThrow())
                .contains("quorum").contains("x-message-ttl").contains("86400000").contains("dlq.webhook.events");
        assertThat(queues.lines().filter(l -> l.startsWith(RabbitMQConfig.DLQ_WEBHOOK_EVENTS_QUEUE + "\t")).findFirst().orElseThrow())
                .contains("quorum").contains("604800000");

        String bindings = rabbit.execInContainer("rabbitmqctl", "list_bindings", "-q",
                "source_name", "destination_name", "routing_key").getStdout();
        assertThat(bindings.lines().filter(l -> l.contains("\t" + RabbitMQConfig.WEBHOOK_EVENTS_QUEUE + "\t")))
                .extracting(l -> l.substring(l.lastIndexOf('\t') + 1))
                .contains("parcel.status.changed.#", "order.created");

        // Real producers publish these exact keys; both must arrive through the exchange.
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, "*", true);
        UUID orderId = UUID.randomUUID();
        ObjectNode created = orderCreated(orderId, merchant);
        ObjectNode status = status(orderId, "PICKUP_ASSIGNED");
        publish(CREATED, created);
        publish(STATUS, status);
        awaitInbound(status);
        assertThat(inboundStatus(created)).isEqualTo("RESOLVED");
        assertThat(inboundStatus(status)).isEqualTo("RESOLVED");
    }

    // --- A. Basic ingestion -------------------------------------------------------------------------------------

    @Test
    void validEventsCreateInboxRowsAndPendingDeliveries() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant, "parcel.status.changed,order.created", true);
        UUID orderId = UUID.randomUUID();
        ObjectNode created = orderCreated(orderId, merchant);
        ObjectNode status = status(orderId, "IN_TRANSIT");

        publish(CREATED, created);
        publish(STATUS, status);
        awaitInbound(status);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT event_type, schema_version, correlation_id::text AS correlation_id, order_id::text AS order_id,
                       processing_status, merchant_id::text AS merchant_id, payload::text AS payload
                FROM inbound_events WHERE event_id = ?::uuid
                """, status.get("eventId").asText());
        assertThat(row).containsEntry("event_type", STATUS).containsEntry("schema_version", "1")
                .containsEntry("correlation_id", status.get("correlationId").asText())
                .containsEntry("order_id", orderId.toString())
                .containsEntry("processing_status", "RESOLVED")
                .containsEntry("merchant_id", merchant.toString());
        assertThat((String) row.get("payload")).contains("IN_TRANSIT").doesNotContain("customerId")
                .doesNotContain(status.get("customerId").asText());

        assertThat(deliveryEndpoints(status)).containsExactly(endpoint.getEndpointId());
        assertThat(deliveryEndpoints(created)).containsExactly(endpoint.getEndpointId());
        assertThat(jdbc.queryForMap("""
                SELECT status, attempt_count, next_attempt_at IS NOT NULL AS scheduled, lease_owner
                FROM webhook_deliveries d JOIN inbound_events e ON e.event_id = d.inbound_event_id
                WHERE e.event_id = ?::uuid
                """, status.get("eventId").asText()))
                .containsEntry("status", "PENDING").containsEntry("attempt_count", 0)
                .containsEntry("scheduled", true).containsEntry("lease_owner", null);
        assertThat(jdbc.queryForObject("SELECT merchant_id::text FROM order_merchant_map WHERE order_id = ?",
                String.class, orderId)).isEqualTo(merchant.toString());
    }

    // --- B. Duplicate broker delivery ---------------------------------------------------------------------------

    @Test
    void sameEventDeliveredTwiceCreatesOneInboxRowAndOneSetOfDeliveries() {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        endpoint(merchant, "parcel.*", true);
        UUID orderId = UUID.randomUUID();
        publish(CREATED, orderCreated(orderId, merchant));
        ObjectNode status = status(orderId, "DELIVERED");
        publish(STATUS, status);
        publish(STATUS, status);
        ObjectNode barrier = barrier();

        awaitInbound(barrier);
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", status.get("eventId").asText())).isEqualTo(1);
        assertThat(deliveryEndpoints(status)).hasSize(2);
        assertThat(dlqDepth()).isZero();
    }

    // --- C. Concurrent duplicate ingestion ----------------------------------------------------------------------

    @Test
    void concurrentIngestionOfTheSameEventCreatesDeliveriesOnce() throws Exception {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        endpoint(merchant, "*", true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));
        ObjectNode status = status(orderId, "OUT_FOR_DELIVERY");
        DecodedInboundEvent event = decode(STATUS, status);

        List<IngestionResult> results = runConcurrently(8, () -> service().ingest(event));

        assertThat(results).filteredOn(r -> r.outcome() != IngestionResult.Outcome.DUPLICATE).hasSize(1);
        assertThat(results.stream().mapToInt(IngestionResult::deliveriesCreated).sum()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", status.get("eventId").asText())).isEqualTo(1);
        assertThat(deliveryEndpoints(status)).hasSize(2);
    }

    @Test
    void statusEventRacingItsOrderCreatedIsNeverLeftParked() throws Exception {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant, STATUS, true);
        for (int round = 0; round < 25; round++) {
            UUID orderId = UUID.randomUUID();
            DecodedInboundEvent created = decode(CREATED, orderCreated(orderId, merchant));
            ObjectNode statusTree = status(orderId, "PICKUP_ASSIGNED");
            DecodedInboundEvent status = decode(STATUS, statusTree);
            List<DecodedInboundEvent> pair = List.of(created, status);
            var index = new java.util.concurrent.atomic.AtomicInteger();

            runConcurrently(2, () -> service().ingest(pair.get(index.getAndIncrement())));

            assertThat(inboundStatus(statusTree)).as("round %d", round).isEqualTo("RESOLVED");
            assertThat(deliveryEndpoints(statusTree)).as("round %d", round).containsExactly(endpoint.getEndpointId());
        }
    }

    // --- D. One merchant, many customers ------------------------------------------------------------------------

    @Test
    void eachParcelOfABulkSubmissionResolvesIndependentlyToItsMerchant() {
        UUID merchantA = UUID.randomUUID();
        WebhookEndpoint endpointA = endpoint(merchantA, STATUS, true);
        UUID a001 = UUID.randomUUID();
        UUID a002 = UUID.randomUUID();
        UUID a003 = UUID.randomUUID();
        // One bulk submission: three orders of one merchant. Each shop order carries the shop as its customer
        // (the order service stores it so), and each resolves on its own.
        for (UUID order : List.of(a001, a002, a003)) {
            publish(CREATED, orderCreated(order, merchantA));
        }
        ObjectNode pickedUp = status(a001, "PICKED_UP");
        ObjectNode inTransit = status(a002, "IN_TRANSIT");
        ObjectNode delivered = status(a003, "DELIVERED");
        publish(STATUS, pickedUp);
        publish(STATUS, inTransit);
        publish(STATUS, delivered);
        awaitInbound(delivered);

        for (ObjectNode event : List.of(pickedUp, inTransit, delivered)) {
            assertThat(inboundMerchant(event)).isEqualTo(merchantA.toString());
            assertThat(deliveryEndpoints(event)).containsExactly(endpointA.getEndpointId());
        }
        // Three independent jobs, each tied to its own order's event.
        assertThat(jdbc.queryForList("""
                SELECT e.order_id::text FROM webhook_deliveries d JOIN inbound_events e ON e.event_id = d.inbound_event_id
                WHERE e.event_type = 'parcel.status.changed'
                """, String.class)).containsExactlyInAnyOrder(a001.toString(), a002.toString(), a003.toString());
    }

    // --- E. Cross-merchant isolation ----------------------------------------------------------------------------

    @Test
    void oneMerchantsEventsNeverReachAnotherMerchantsEndpoints() {
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();
        WebhookEndpoint endpointA = endpoint(merchantA, "*", true);
        endpoint(merchantB, "*", true);
        UUID orderA = UUID.randomUUID();
        UUID orderB = UUID.randomUUID();
        publish(CREATED, orderCreated(orderA, merchantA));
        publish(CREATED, orderCreated(orderB, merchantB));
        ObjectNode statusA = status(orderA, "DELIVERED");
        // A status event for an order nobody has announced must not be broadcast to anyone.
        ObjectNode unknownOrder = status(UUID.randomUUID(), "DELIVERED");
        publish(STATUS, statusA);
        publish(STATUS, unknownOrder);
        awaitInbound(unknownOrder);

        assertThat(deliveryEndpoints(statusA)).containsExactly(endpointA.getEndpointId());
        assertThat(deliveryEndpoints(unknownOrder)).isEmpty();
        assertThat(inboundStatus(unknownOrder)).isEqualTo("AWAITING_MERCHANT");
        assertThat(count("""
                SELECT count(*) FROM webhook_deliveries d JOIN inbound_events e ON e.event_id = d.inbound_event_id
                WHERE e.order_id = ? AND d.merchant_id <> ?
                """, orderA, merchantA)).isZero();
    }

    // --- F. Multiple endpoints of one merchant ------------------------------------------------------------------

    @Test
    void everyMatchingEndpointGetsItsOwnDeliveryAndAPausedOneKeepsItForLater() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint exact = endpoint(merchant, STATUS, true);
        WebhookEndpoint wildcard = endpoint(merchant, "parcel.*", true);
        endpoint(merchant, CREATED, true);                 // different event type
        WebhookEndpoint paused = endpoint(merchant, STATUS, false);
        endpoint(merchant, ",parcel, parcel.#", true);     // legacy row with invalid tokens: matches nothing
        UUID orderId = UUID.randomUUID();
        publish(CREATED, orderCreated(orderId, merchant));
        ObjectNode status = status(orderId, "IN_TRANSIT");
        publish(STATUS, status);
        awaitInbound(status);

        assertThat(deliveryEndpoints(status)).containsExactlyInAnyOrder(exact.getEndpointId(), wildcard.getEndpointId(),
                paused.getEndpointId());
        assertThat(count("SELECT count(DISTINCT delivery_id) FROM webhook_deliveries d JOIN inbound_events e "
                + "ON e.event_id = d.inbound_event_id WHERE e.event_id = ?::uuid", status.get("eventId").asText())).isEqualTo(3);
    }

    // --- Merchant resolution edge cases ---------------------------------------------------------------------------

    @Test
    void statusEventArrivingBeforeItsOrderIsParkedThenResolvedByOrderCreated() {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ObjectNode early = status(orderId, "PICKUP_ASSIGNED");
        publish(STATUS, early);
        awaitInbound(early);
        assertThat(inboundStatus(early)).isEqualTo("AWAITING_MERCHANT");
        assertThat(deliveryEndpoints(early)).isEmpty();

        ObjectNode created = orderCreated(orderId, merchant);
        created.put("externalRef", REFERENCE);
        publish(CREATED, created);
        awaitInbound(created);
        assertThat(inboundStatus(early)).isEqualTo("RESOLVED");
        assertThat(deliveryEndpoints(early)).containsExactly(endpoint.getEndpointId());
        assertThat(storedReference(orderId)).isEqualTo(REFERENCE);
        assertThat(dlqDepth()).isZero();
    }

    @Test
    void customerOrderEventsAreResolvedAsHavingNoMerchant() {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, "*", true);
        UUID orderId = UUID.randomUUID();
        ObjectNode early = status(orderId, "CREATED");
        publish(STATUS, early);
        ObjectNode created = orderCreated(orderId, null);
        publish(CREATED, created);
        ObjectNode later = status(orderId, "DELIVERED");
        publish(STATUS, later);
        awaitInbound(later);

        assertThat(inboundStatus(early)).isEqualTo("NO_MERCHANT");
        assertThat(inboundStatus(created)).isEqualTo("NO_MERCHANT");
        assertThat(inboundStatus(later)).isEqualTo("NO_MERCHANT");
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isZero();
    }

    @Test
    void conflictingOwnershipClaimIsDeadLetteredAndTheFirstOwnerKept() {
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();
        endpoint(merchantB, "*", true);
        UUID orderId = UUID.randomUUID();
        ObjectNode first = orderCreated(orderId, merchantA);
        first.put("externalRef", REFERENCE);
        publish(CREATED, first);
        ObjectNode conflicting = orderCreated(orderId, merchantB);
        conflicting.put("externalRef", "OTHER-SHOP-REF");
        publish(CREATED, conflicting);

        Message dead = awaitDeadLetter();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo(conflicting.toString());
        assertThat(jdbc.queryForObject("SELECT merchant_id::text FROM order_merchant_map WHERE order_id = ?",
                String.class, orderId)).isEqualTo(merchantA.toString());
        assertThat(storedReference(orderId)).isEqualTo(REFERENCE);
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", conflicting.get("eventId").asText())).isZero();
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isZero();
    }

    // --- L. Merchant order reference (Step 18) ---------------------------------------------------------------------

    /** Every special character the order service allows. */
    private static final String REFERENCE = "A-1._:/#z";

    @Test
    void merchantOrderStoresItsReferenceExactly() {
        UUID merchant = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ObjectNode created = orderCreated(orderId, merchant);
        created.put("externalRef", REFERENCE);
        publish(CREATED, created);
        awaitInbound(created);

        assertThat(jdbc.queryForMap("""
                SELECT merchant_id::text AS merchant_id, merchant_order_ref, source_event_id::text AS source_event_id
                FROM order_merchant_map WHERE order_id = ?
                """, orderId))
                .containsEntry("merchant_id", merchant.toString())
                .containsEntry("merchant_order_ref", REFERENCE)
                .containsEntry("source_event_id", created.get("eventId").asText());
        assertThat(dlqDepth()).isZero();
    }

    @Test
    void merchantOrderPublishedBeforeTheFieldStoresNoReference() {
        UUID merchant = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        assertThat(ingest(CREATED, orderCreated(orderId, merchant)).outcome()).isEqualTo(IngestionResult.Outcome.RESOLVED);
        assertThat(jdbc.queryForObject("SELECT merchant_id::text FROM order_merchant_map WHERE order_id = ?",
                String.class, orderId)).isEqualTo(merchant.toString());
        assertThat(storedReference(orderId)).isNull();
    }

    @Test
    void customerOrdersNeverGetAMerchantReference() {
        UUID customerOrder = UUID.randomUUID();
        ObjectNode own = orderCreated(customerOrder, null);
        own.put("externalRef", REFERENCE);
        UUID namingAShop = UUID.randomUUID();
        ObjectNode naming = orderCreated(namingAShop, null);
        naming.put("merchantId", UUID.randomUUID().toString());
        naming.put("externalRef", REFERENCE);

        assertThat(ingest(CREATED, own).outcome()).isEqualTo(IngestionResult.Outcome.NO_MERCHANT);
        assertThat(ingest(CREATED, naming).outcome()).isEqualTo(IngestionResult.Outcome.NO_MERCHANT);
        // The order is still recorded (so its status events are not parked), but with no merchant and no reference.
        for (UUID orderId : List.of(customerOrder, namingAShop)) {
            assertThat(jdbc.queryForMap(
                    "SELECT merchant_id, merchant_order_ref FROM order_merchant_map WHERE order_id = ?", orderId))
                    .containsEntry("merchant_id", null).containsEntry("merchant_order_ref", null);
        }
    }

    @Test
    void sameOrderCreatedAgainChangesNothing() {
        UUID merchant = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ObjectNode created = orderCreated(orderId, merchant);
        created.put("externalRef", REFERENCE);

        assertThat(ingest(CREATED, created).outcome()).isEqualTo(IngestionResult.Outcome.RESOLVED);
        assertThat(ingest(CREATED, created).outcome()).isEqualTo(IngestionResult.Outcome.DUPLICATE);
        assertThat(count("SELECT count(*) FROM order_merchant_map WHERE order_id = ?", orderId)).isEqualTo(1);
        assertThat(storedReference(orderId)).isEqualTo(REFERENCE);
    }

    @Test
    void laterOrderCreatedNeverReplacesTheStoredReference() {
        UUID merchant = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ObjectNode first = orderCreated(orderId, merchant);
        first.put("externalRef", REFERENCE);
        ingest(CREATED, first);

        // Same owner, new event ids: one without a reference, one with another reference.
        ObjectNode withoutReference = orderCreated(orderId, merchant);
        ObjectNode otherReference = orderCreated(orderId, merchant);
        otherReference.put("externalRef", "SHOP-OTHER");
        assertThat(ingest(CREATED, withoutReference).outcome()).isEqualTo(IngestionResult.Outcome.RESOLVED);
        assertThat(ingest(CREATED, otherReference).outcome()).isEqualTo(IngestionResult.Outcome.RESOLVED);

        assertThat(count("SELECT count(*) FROM order_merchant_map WHERE order_id = ?", orderId)).isEqualTo(1);
        assertThat(storedReference(orderId)).isEqualTo(REFERENCE);
        assertThat(jdbc.queryForObject("SELECT source_event_id::text FROM order_merchant_map WHERE order_id = ?",
                String.class, orderId)).isEqualTo(first.get("eventId").asText());
    }

    // --- H. Database failure ------------------------------------------------------------------------------------

    @Test
    void hubStepsInsideTheSameStatusSendNothing() {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));

        ObjectNode handedIn = status(orderId, "IN_TRANSIT");
        handedIn.put("previousPublicStatus", "PICKED_UP");
        ObjectNode outbound = status(orderId, "IN_TRANSIT");
        outbound.put("previousPublicStatus", "IN_TRANSIT");

        assertThat(ingest(STATUS, handedIn).deliveriesCreated()).isEqualTo(1);
        IngestionResult repeat = ingest(STATUS, outbound);

        assertThat(repeat.outcome()).isEqualTo(IngestionResult.Outcome.NO_CHANGE);
        assertThat(repeat.deliveriesCreated()).isZero();
        assertThat(deliveryEndpoints(outbound)).isEmpty();
    }

    // --- K. Real producer event shapes (R0: upstream fixes of PR #212) -----------------------------------------
    //
    // Built from the shared contract records with the producers' JSON converter (Jackson2JsonMessageConverter),
    // in the order and with the fields customer-order-service and delivery-execution-service publish them, and sent
    // through the real broker topology.

    @Test
    void cancellationAfterPickupAssignmentReachesTheMerchantOnceInOrder() throws Exception {
        UUID merchant = UUID.randomUUID();
        WebhookEndpoint endpoint = endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        String trackingNumber = "SD-COL-20261129-4821";
        Instant booked = Instant.parse("2026-11-29T08:00:00.123456Z");
        UUID bookingCorrelation = UUID.randomUUID();
        UUID assignmentCorrelation = UUID.randomUUID();
        UUID cancelCorrelation = UUID.randomUUID();

        // customer-order-service OrderEventPublisher.publishOrderCreated: order.created, then null -> CREATED.
        publishEvent(EventRoutingKeys.ORDER_CREATED, new OrderCreatedEvent(UUID.randomUUID(), bookingCorrelation,
                orderId, trackingNumber, merchant, merchant, SriLankanDistrict.COLOMBO, SriLankanDistrict.KANDY,
                OrderSpeed.STANDARD, null, null, "LKR", booked, null, null, null, null));
        ParcelStatusChangedEvent created = new ParcelStatusChangedEvent(UUID.randomUUID(), bookingCorrelation,
                trackingNumber, orderId, merchant, null, PublicOrderStatus.CREATED, InternalQueueStatus.CREATED,
                SriLankanDistrict.COLOMBO, SriLankanDistrict.KANDY, null, booked);
        publishEvent(EventRoutingKeys.PARCEL_STATUS_CHANGED, created);

        // delivery-execution-service, on dispatch.courier.assigned: CREATED -> ASSIGNED, carrying the assignment's
        // correlation id (dispatch no longer publishes its own PICKUP_ASSIGNED). A later reassignment reports
        // ASSIGNED -> ASSIGNED, which changes no public status.
        ParcelStatusChangedEvent assigned = deliveryStatusEvent(orderId, trackingNumber, merchant,
                DeliveryState.CREATED, DeliveryState.ASSIGNED, assignmentCorrelation, booked.plusSeconds(60));
        ParcelStatusChangedEvent reassigned = deliveryStatusEvent(orderId, trackingNumber, merchant,
                DeliveryState.ASSIGNED, DeliveryState.ASSIGNED, UUID.randomUUID(), booked.plusSeconds(90));
        publishEvent(EventRoutingKeys.PARCEL_STATUS_CHANGED, assigned);
        publishEvent(EventRoutingKeys.PARCEL_STATUS_CHANGED, reassigned);

        // customer-order-service publishOrderCancelled (a dispatcher's cancel, or a rejected fee revision), after the
        // fix: order.cancelled, then the status event with the status from before the cancellation.
        publishEvent(EventRoutingKeys.ORDER_CANCELLED, new OrderCancelledEvent(UUID.randomUUID(), cancelCorrelation,
                orderId, merchant, "Customer rejected courier fee revision of LKR 950.00", "CUSTOMER",
                booked.plusSeconds(120)));
        ParcelStatusChangedEvent cancelled = new ParcelStatusChangedEvent(UUID.randomUUID(), cancelCorrelation,
                trackingNumber, orderId, merchant, PublicOrderStatus.PICKUP_ASSIGNED, PublicOrderStatus.CANCELLED,
                InternalQueueStatus.CANCELLED, SriLankanDistrict.COLOMBO, SriLankanDistrict.KANDY, null,
                booked.plusSeconds(120));
        publishEvent(EventRoutingKeys.PARCEL_STATUS_CHANGED, cancelled);
        awaitInbound(barrier());

        // The assignment is ingested; the cancellation is accepted, not dropped as NO_CHANGE, and is its own event.
        for (ParcelStatusChangedEvent event : List.of(created, assigned, cancelled)) {
            assertThat(inboundStatus(event.eventId())).as(event.newPublicStatus().name()).isEqualTo("RESOLVED");
            assertThat(inboundMerchant(event.eventId())).isEqualTo(merchant.toString());
            assertThat(deliveryEndpoints(event.eventId())).as(event.newPublicStatus().name())
                    .containsExactly(endpoint.getEndpointId());
            // The webhook service keeps the producer's correlation id; it never makes one up.
            assertThat(jdbc.queryForObject("SELECT correlation_id FROM inbound_events WHERE event_id = ?",
                    UUID.class, event.eventId())).isEqualTo(event.correlationId());
        }
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?", reassigned.eventId())).isZero();
        // order.cancelled and dispatch.courier.assigned are not bound to this service: the status events above are
        // the only path, so exactly one webhook per public status change.
        assertThat(count("SELECT count(*) FROM inbound_events WHERE order_id = ?", orderId)).isEqualTo(4);
        assertThat(count("""
                SELECT count(*) FROM webhook_deliveries d JOIN inbound_events e ON e.event_id = d.inbound_event_id
                WHERE e.order_id = ? AND e.event_type = 'parcel.status.changed'
                """, orderId)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM webhook_deliveries WHERE merchant_id <> ?", merchant)).isZero();
        assertThat(dlqDepth()).isZero();

        // The body the worker would sign and send, built the way DeliveryProcessor builds it.
        JsonNode body = mapper.readTree(context.getBean(WebhookPayloadFactory.class).buildBytes(PayloadSource.from(
                context.getBean(InboundEventRepository.class).findById(cancelled.eventId()).orElseThrow(),
                context.getBean(OrderMerchantMappingRepository.class).findById(orderId).orElseThrow())));
        assertThat(body.path("id").asText()).isEqualTo(cancelled.eventId().toString());
        assertThat(body.path("type").asText()).isEqualTo(STATUS);
        assertThat(body.path("apiVersion").asInt()).isEqualTo(1);
        assertThat(Instant.parse(body.path("occurredAt").asText())).isEqualTo(booked.plusSeconds(120));
        JsonNode data = body.path("data");
        assertThat(data.path("orderId").asText()).isEqualTo(orderId.toString());
        assertThat(data.path("trackingNumber").asText()).isEqualTo(trackingNumber);
        // Booked with the 17-argument constructor (no externalRef): the field is present and null.
        assertThat(data.has("merchantOrderReference")).isTrue();
        assertThat(data.get("merchantOrderReference").isNull()).isTrue();
        assertThat(data.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(data.path("previousStatus").asText()).isEqualTo("PICKUP_ASSIGNED");
        assertThat(data.path("failureReason").isNull()).isTrue();
        assertThat(body.toString()).doesNotContain(merchant.toString()).doesNotContain(cancelCorrelation.toString())
                .doesNotContain("internalSubStatus").doesNotContain("COLOMBO");

        // Ordering per endpoint and order: only the oldest open job is claimable; the cancellation comes last.
        DeliveryJobRepository jobs = context.getBean(DeliveryJobRepository.class);
        List<UUID> sentInOrder = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            List<ClaimedDelivery> claimed = jobs.claimDue("r0-it", Duration.ofMinutes(1), 10, 3);
            assertThat(claimed).hasSize(1);
            sentInOrder.add(claimed.getFirst().inboundEventId());
            jdbc.update("UPDATE webhook_deliveries SET status = 'SUCCEEDED', lease_owner = NULL, "
                    + "lease_expires_at = NULL WHERE delivery_id = ?", claimed.getFirst().deliveryId());
        }
        assertThat(sentInOrder).containsExactly(created.eventId(), assigned.eventId(), cancelled.eventId());
    }

    @Test
    void preFixCancellationShapeIsStillDroppedAsNoChange() {
        // Before PR #212 the order service read the status after setting it, so cancellations arrived as
        // CANCELLED -> CANCELLED. That shape is, by design, no change: this is why the upstream fix was needed.
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));
        ObjectNode broken = status(orderId, "CANCELLED");
        broken.put("previousPublicStatus", "CANCELLED");

        IngestionResult result = ingest(STATUS, broken);

        assertThat(result.outcome()).isEqualTo(IngestionResult.Outcome.NO_CHANGE);
        assertThat(deliveryEndpoints(broken)).isEmpty();
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid",
                broken.get("eventId").asText())).isZero();
    }

    @Test
    void customerOrderThatNamesAShopNeverReachesTheShop() {
        UUID shop = UUID.randomUUID();
        endpoint(shop, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ObjectNode created = orderCreated(orderId, null);
        created.put("merchantId", shop.toString()); // a customer's own order that names the shop

        assertThat(ingest(CREATED, created).outcome()).isEqualTo(IngestionResult.Outcome.NO_MERCHANT);
        ObjectNode status = status(orderId, "PICKED_UP");
        assertThat(ingest(STATUS, status).deliveriesCreated()).isZero();
        assertThat(deliveryEndpoints(status)).isEmpty();
    }

    @Test
    void transientDatabaseFailureIsRetriedAndPersistedOnce() {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));
        installDeliveryInsertFailure(2);

        ObjectNode status = status(orderId, "IN_TRANSIT");
        publish(STATUS, status);
        awaitInbound(status);

        assertThat(jdbc.queryForObject("SELECT last_value FROM test_delivery_attempts", Long.class)).isEqualTo(3L);
        assertThat(deliveryEndpoints(status)).hasSize(1);
        assertThat(dlqDepth()).isZero();
    }

    @Test
    void persistentDatabaseFailureIsNeverAcknowledgedAsPersistedAndCanBeReplayed() {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));
        installDeliveryInsertFailure(1_000);

        ObjectNode status = status(orderId, "IN_TRANSIT");
        publish(STATUS, status);
        Message dead = awaitDeadLetter();

        // Every attempt rolled back: no inbox row claims the event was processed.
        assertThat(jdbc.queryForObject("SELECT last_value FROM test_delivery_attempts", Long.class)).isEqualTo(3L);
        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", status.get("eventId").asText())).isZero();
        assertThat(xDeathCount(dead)).isEqualTo(1L);
        assertThat(queueDepth()).isZero();

        // After recovery an operator republishes the dead letter with its original routing key.
        jdbc.execute("DROP TRIGGER fail_delivery_insert ON webhook_deliveries");
        template.send(RabbitMQConfig.EVENTS_EXCHANGE, originalRoutingKey(dead), dead);
        awaitInbound(status);
        assertThat(deliveryEndpoints(status)).hasSize(1);
    }

    // --- I. Commit succeeded, acknowledgement lost --------------------------------------------------------------

    @Test
    void redeliveryAfterCommittedButUnacknowledgedMessageCreatesNoDuplicates() throws Exception {
        UUID merchant = UUID.randomUUID();
        endpoint(merchant, STATUS, true);
        endpoint(merchant, "*", true);
        UUID orderId = UUID.randomUUID();
        ingest(CREATED, orderCreated(orderId, merchant));
        ObjectNode status = status(orderId, "DELIVERED");

        listener().stop();
        publish(STATUS, status);

        // Take the message with manual acknowledgement on a raw connection, run the real consumer (its transaction
        // commits), then drop the connection without acknowledging: exactly a crash between commit and ack.
        var factory = new com.rabbitmq.client.ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(rabbit.getAmqpPort());
        factory.setUsername("webhook-it");
        factory.setPassword("webhook-it");
        try (var connection = factory.newConnection()) {
            var channel = connection.createChannel();
            GetResponse[] holder = new GetResponse[1];
            await().atMost(WAIT).until(() -> (holder[0] = channel.basicGet(RabbitMQConfig.WEBHOOK_EVENTS_QUEUE, false)) != null);
            GetResponse response = holder[0];
            MessageProperties properties = new DefaultMessagePropertiesConverter()
                    .toMessageProperties(response.getProps(), response.getEnvelope(), "UTF-8");
            context.getBean(InboundEventConsumer.class).onMessage(new Message(response.getBody(), properties));
            assertThat(deliveryEndpoints(status)).hasSize(2);
            // No basicAck: closing the connection returns the message to the queue.
        }

        listener().start();
        ObjectNode barrier = barrier();
        awaitInbound(barrier);

        assertThat(count("SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", status.get("eventId").asText())).isEqualTo(1);
        assertThat(deliveryEndpoints(status)).hasSize(2);
        assertThat(queueDepth()).isZero();
        assertThat(dlqDepth()).isZero();
    }

    // --- J. Malformed and unsupported messages ------------------------------------------------------------------

    @Test
    void malformedMessageIsDeadLetteredOnceAndDoesNotBlockTheQueue() {
        template.send(RabbitMQConfig.EVENTS_EXCHANGE, STATUS,
                new Message("not-json".getBytes(StandardCharsets.UTF_8), new MessageProperties()));
        ObjectNode barrier = barrier();
        awaitInbound(barrier);

        Message dead = awaitDeadLetter();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo("not-json");
        assertThat(xDeathCount(dead)).isEqualTo(1L);
        assertThat(originalRoutingKey(dead)).isEqualTo(STATUS);
        // Not requeued: nothing left on either queue afterwards.
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(queueDepth()).isZero();
            assertThat(dlqDepth()).isZero();
        });
    }

    @Test
    void invalidAndUnsupportedEventsAreDeadLetteredWithoutSideEffects() {
        ObjectNode missingId = status(UUID.randomUUID(), "DELIVERED");
        missingId.remove("eventId");
        publish(STATUS, missingId);

        Message futureVersion = message(status(UUID.randomUUID(), "DELIVERED"));
        futureVersion.getMessageProperties().setHeader(InboundEventDecoder.SCHEMA_VERSION_HEADER, "2");
        template.send(RabbitMQConfig.EVENTS_EXCHANGE, STATUS, futureVersion);

        // Bound for broker parity, never supported: must not be silently dropped.
        publish("webhook.dispatch.requested", status(UUID.randomUUID(), "DELIVERED"));

        ObjectNode barrier = barrier();
        awaitInbound(barrier);
        List<String> deadKeys = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            deadKeys.add(originalRoutingKey(awaitDeadLetter()));
        }
        assertThat(deadKeys).containsExactlyInAnyOrder(STATUS, STATUS, "webhook.dispatch.requested");
        assertThat(count("SELECT count(*) FROM inbound_events")).isEqualTo(1); // the barrier only
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private org.springframework.amqp.rabbit.listener.MessageListenerContainer listener() {
        return context.getBean(RabbitListenerEndpointRegistry.class).getListenerContainer(InboundEventConsumer.LISTENER_ID);
    }

    private InboundEventIngestionService service() {
        return context.getBean(InboundEventIngestionService.class);
    }

    private WebhookEndpoint endpoint(UUID merchant, String subscriptions, boolean active) {
        // Saved directly so tests can also create legacy rows that the API would reject.
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId(UUID.randomUUID())
                .merchantId(merchant)
                .targetUrl("https://merchant.example.com/hooks/" + UUID.randomUUID())
                .subscribedEvents(subscriptions)
                .active(active)
                .build();
        context.getBean(EndpointSecretService.class).seal(endpoint, "whsec_test");
        return endpoints.save(endpoint);
    }

    private ObjectNode base(UUID orderId) {
        ObjectNode tree = mapper.createObjectNode();
        tree.put("eventId", UUID.randomUUID().toString());
        tree.put("correlationId", UUID.randomUUID().toString());
        tree.put("orderId", orderId.toString());
        tree.put("customerId", UUID.randomUUID().toString());
        tree.put("timestamp", Instant.now().toString());
        return tree;
    }

    private ObjectNode orderCreated(UUID orderId, UUID merchantId) {
        ObjectNode tree = base(orderId);
        tree.put("trackingNumber", "SD-COL-20261110-" + (1000 + (int) (Math.random() * 9000)));
        if (merchantId != null) {
            // A shop's order names the shop as its customer.
            tree.put("customerId", merchantId.toString());
            tree.put("merchantId", merchantId.toString());
        }
        tree.put("pickupDistrict", "COLOMBO");
        tree.put("deliveryDistrict", "KANDY");
        return tree;
    }

    private ObjectNode status(UUID orderId, String newStatus) {
        ObjectNode tree = base(orderId);
        tree.put("trackingNumber", "SD-" + orderId.toString().substring(0, 8).toUpperCase());
        tree.put("newPublicStatus", newStatus);
        tree.put("district", "COLOMBO");
        return tree;
    }

    /** A valid event for an order no merchant owns; once it is in the inbox, all earlier messages were consumed. */
    private ObjectNode barrier() {
        ObjectNode tree = status(UUID.randomUUID(), "CREATED");
        publish(STATUS, tree);
        return tree;
    }

    private Message message(ObjectNode tree) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        return new Message(tree.toString().getBytes(StandardCharsets.UTF_8), properties);
    }

    private void publish(String routingKey, ObjectNode tree) {
        template.send(RabbitMQConfig.EVENTS_EXCHANGE, routingKey, message(tree));
    }

    /** Sends a contract record as the producers do: Jackson2JsonMessageConverter over a Spring Boot ObjectMapper. */
    private void publishEvent(String routingKey, Object event) {
        template.send(RabbitMQConfig.EVENTS_EXCHANGE, routingKey,
                new Jackson2JsonMessageConverter(mapper).toMessage(event, new MessageProperties()));
    }

    /** The status event delivery-execution-service's {@code PublishStateTransitionAction} builds for a transition. */
    private static ParcelStatusChangedEvent deliveryStatusEvent(UUID orderId, String trackingNumber, UUID customerId,
                                                                DeliveryState from, DeliveryState to,
                                                                UUID correlationId, Instant at) {
        return new ParcelStatusChangedEvent(UUID.randomUUID(), correlationId, trackingNumber, orderId, customerId,
                PublicOrderStatus.fromDeliveryState(from), PublicOrderStatus.fromDeliveryState(to),
                InternalQueueStatus.fromDeliveryState(to), SriLankanDistrict.COLOMBO, SriLankanDistrict.KANDY, null, at);
    }

    private DecodedInboundEvent decode(String routingKey, ObjectNode tree) {
        Message message = message(tree);
        message.getMessageProperties().setReceivedRoutingKey(routingKey);
        return context.getBean(InboundEventDecoder.class).decode(message);
    }

    private IngestionResult ingest(String routingKey, ObjectNode tree) {
        return service().ingest(decode(routingKey, tree));
    }

    private <T> List<T> runConcurrently(int threads, java.util.concurrent.Callable<T> task) throws Exception {
        try (var executor = Executors.newFixedThreadPool(threads)) {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!go.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("start timed out");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private void installDeliveryInsertFailure(int failAttempts) {
        // Sequences are not transactional, so they count attempts even though each failed transaction rolls back.
        jdbc.execute("CREATE SEQUENCE test_delivery_attempts");
        jdbc.execute("""
                CREATE FUNCTION test_delivery_failure() RETURNS trigger AS $$
                BEGIN
                    IF nextval('test_delivery_attempts') <= %d THEN
                        RAISE EXCEPTION 'intentional test-only database failure';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """.formatted(failAttempts));
        jdbc.execute("CREATE TRIGGER fail_delivery_insert BEFORE INSERT ON webhook_deliveries "
                + "FOR EACH ROW EXECUTE FUNCTION test_delivery_failure()");
    }

    private void awaitInbound(ObjectNode event) {
        await().atMost(WAIT).untilAsserted(() -> assertThat(count(
                "SELECT count(*) FROM inbound_events WHERE event_id = ?::uuid", event.get("eventId").asText())).isEqualTo(1));
    }

    private String inboundStatus(ObjectNode event) {
        return inboundStatus(UUID.fromString(event.get("eventId").asText()));
    }

    private String inboundStatus(UUID eventId) {
        return jdbc.queryForObject("SELECT processing_status FROM inbound_events WHERE event_id = ?",
                String.class, eventId);
    }

    private String inboundMerchant(ObjectNode event) {
        return inboundMerchant(UUID.fromString(event.get("eventId").asText()));
    }

    private String inboundMerchant(UUID eventId) {
        return jdbc.queryForObject("SELECT merchant_id::text FROM inbound_events WHERE event_id = ?",
                String.class, eventId);
    }

    private List<UUID> deliveryEndpoints(ObjectNode event) {
        return deliveryEndpoints(UUID.fromString(event.get("eventId").asText()));
    }

    private List<UUID> deliveryEndpoints(UUID eventId) {
        return jdbc.queryForList("SELECT endpoint_id FROM webhook_deliveries WHERE inbound_event_id = ?",
                UUID.class, eventId);
    }

    private String storedReference(UUID orderId) {
        return jdbc.queryForObject("SELECT merchant_order_ref FROM order_merchant_map WHERE order_id = ?",
                String.class, orderId);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private Message awaitDeadLetter() {
        Message[] result = new Message[1];
        await().atMost(WAIT).untilAsserted(() -> {
            result[0] = template.receive(RabbitMQConfig.DLQ_WEBHOOK_EVENTS_QUEUE);
            assertThat(result[0]).isNotNull();
        });
        return result[0];
    }

    private int queueDepth() {
        return admin.getQueueInfo(RabbitMQConfig.WEBHOOK_EVENTS_QUEUE).getMessageCount();
    }

    private int dlqDepth() {
        return admin.getQueueInfo(RabbitMQConfig.DLQ_WEBHOOK_EVENTS_QUEUE).getMessageCount();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstDeath(Message dead) {
        Object header = dead.getMessageProperties().getHeaders().get("x-death");
        assertThat(header).isInstanceOf(List.class);
        return ((List<Map<String, Object>>) header).getFirst();
    }

    private static long xDeathCount(Message dead) {
        return ((Number) firstDeath(dead).get("count")).longValue();
    }

    @SuppressWarnings("unchecked")
    private static String originalRoutingKey(Message dead) {
        return ((List<Object>) firstDeath(dead).get("routing-keys")).getFirst().toString();
    }
}
