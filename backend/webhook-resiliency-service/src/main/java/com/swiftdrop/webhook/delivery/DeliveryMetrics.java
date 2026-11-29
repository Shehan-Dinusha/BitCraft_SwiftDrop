package com.swiftdrop.webhook.delivery;

import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository.BacklogSnapshot;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.ToDoubleFunction;

/**
 * Delivery metrics (Step 16). All tags are bounded enums; no id, URL, merchant, message or secret is ever a tag.
 *
 * <ul>
 *   <li>{@value #ATTEMPTS} (counter, tags {@code outcome} ∈ succeeded | retry | permanent_failure | exhausted and
 *       {@code errorClass} ∈ {@link AttemptErrorClass} names | none): one per <b>stored</b> delivery attempt, counted
 *       after its transaction commits. A stale result (lease lost) stores nothing and is not counted; its attempt is
 *       the {@code UNKNOWN} one lease recovery stores and counts. Test pings are not delivery attempts.</li>
 *   <li>{@value #LATENCY} (timer, tag {@code outcome}): the sender's measured duration of a stored attempt. Recovered
 *       attempts have no known duration and are not timed.</li>
 *   <li>Gauges read one cached {@link BacklogSnapshot}, refreshed at most every {@code webhook.metrics.backlog-refresh}
 *       (default 15 s) with a single query, so scrapes never hammer the database:
 *       {@value #DUE} (deliveries the worker could claim now, by exactly the claim query's rules),
 *       {@value #OLDEST_DUE} (seconds since the oldest of those became due; 0 when none),
 *       {@value #AWAITING_MERCHANT} (inbound events parked as AWAITING_MERCHANT),
 *       {@value #DEAD} (deliveries in DEAD, originals and replays).
 *       If a refresh fails, the gauges report NaN (unknown) until the next successful one; metrics never throw into
 *       delivery or scrape paths.</li>
 * </ul>
 */
@Slf4j
@Component
public class DeliveryMetrics {

    public static final String ATTEMPTS = "webhook.delivery.attempts";
    public static final String LATENCY = "webhook.delivery.latency";
    public static final String DUE = "webhook.delivery.due";
    public static final String OLDEST_DUE = "webhook.delivery.due.oldest.age";
    public static final String AWAITING_MERCHANT = "webhook.inbound.awaiting.merchant";
    public static final String DEAD = "webhook.delivery.dead";

    private final MeterRegistry registry;
    private final DeliveryJobRepository repository;
    private final int maxAttempts;
    private final long refreshNanos;
    private final LongSupplier nanoTime;

    private volatile BacklogSnapshot snapshot;
    private volatile long refreshedAt;
    private volatile boolean refreshed;

    @Autowired
    public DeliveryMetrics(MeterRegistry registry, DeliveryJobRepository repository, DeliveryRetryPolicy retryPolicy,
                           @Value("${webhook.metrics.backlog-refresh:15s}") Duration backlogRefresh) {
        this(registry, repository, retryPolicy.maxAttempts(), backlogRefresh, System::nanoTime);
    }

    DeliveryMetrics(MeterRegistry registry, DeliveryJobRepository repository, int maxAttempts, Duration backlogRefresh,
                    LongSupplier nanoTime) {
        this.registry = registry;
        this.repository = repository;
        this.maxAttempts = maxAttempts;
        this.refreshNanos = backlogRefresh.toNanos();
        this.nanoTime = nanoTime;
        // Present from startup, so /actuator/metrics/webhook.delivery.attempts answers before the first attempt.
        attempts("succeeded", "none");
        if (repository != null) {
            gauge(DUE, "Deliveries the worker could claim now", "deliveries", BacklogSnapshot::due);
            gauge(OLDEST_DUE, "Seconds since the oldest claimable delivery became due (0 when none)", "seconds",
                    BacklogSnapshot::oldestDueSeconds);
            gauge(AWAITING_MERCHANT, "Inbound events waiting for their order.created", "events",
                    BacklogSnapshot::awaitingMerchant);
            gauge(DEAD, "Deliveries in DEAD (failed for good)", "deliveries", BacklogSnapshot::dead);
        }
    }

    /** Metrics that count and time in memory only, for components built outside Spring (tests, tools). */
    public static DeliveryMetrics inMemory() {
        return new DeliveryMetrics(new SimpleMeterRegistry(), null, 1, Duration.ofSeconds(15), System::nanoTime);
    }

    /** One stored attempt: its policy decision, error class and measured duration. Counted after commit. */
    public void attemptStored(RetryDecision decision, AttemptErrorClass errorClass, int latencyMs) {
        afterCommit(() -> {
            String outcome = outcome(decision);
            attempts(outcome, errorClass(errorClass)).increment();
            Timer.builder(LATENCY).description("Duration of a stored webhook delivery attempt")
                    .tag("outcome", outcome).register(registry)
                    .record(Duration.ofMillis(Math.max(0, latencyMs)));
        });
    }

    /** One attempt closed by lease recovery (outcome unknown): counted, not timed. */
    public void attemptRecovered(RetryDecision decision) {
        afterCommit(() -> attempts(outcome(decision), errorClass(AttemptErrorClass.UNKNOWN)).increment());
    }

    private Counter attempts(String outcome, String errorClass) {
        return Counter.builder(ATTEMPTS).description("Stored webhook delivery attempts")
                .tag("outcome", outcome).tag("errorClass", errorClass).register(registry);
    }

    static String outcome(RetryDecision decision) {
        return switch (decision.kind()) {
            case SUCCEEDED -> "succeeded";
            case RETRY -> "retry";
            case DEAD -> decision.deadReason() == RetryDecision.DeadReason.ATTEMPTS_EXHAUSTED ? "exhausted" : "permanent_failure";
        };
    }

    private static String errorClass(AttemptErrorClass errorClass) {
        return errorClass == null ? "none" : errorClass.name();
    }

    private static void afterCommit(Runnable action) {
        Runnable safe = () -> {
            try {
                action.run();
            } catch (RuntimeException failure) {
                log.warn("Delivery metric not recorded ({})", failure.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safe.run();
                }
            });
        } else {
            safe.run();
        }
    }

    private void gauge(String name, String description, String unit, ToDoubleFunction<BacklogSnapshot> value) {
        Gauge.builder(name, this, metrics -> metrics.read(value)).description(description).baseUnit(unit)
                .strongReference(true).register(registry);
    }

    private double read(ToDoubleFunction<BacklogSnapshot> value) {
        BacklogSnapshot current = current();
        return current == null ? Double.NaN : value.applyAsDouble(current);
    }

    /** The cached snapshot, refreshed with one query when older than the refresh interval. Never throws. */
    synchronized BacklogSnapshot current() {
        long now = nanoTime.getAsLong();
        if (refreshed && now - refreshedAt < refreshNanos) {
            return snapshot;
        }
        refreshed = true;
        refreshedAt = now;
        try {
            snapshot = repository.backlogSnapshot(maxAttempts);
        } catch (RuntimeException failure) {
            snapshot = null;
            log.warn("Delivery backlog metrics unavailable ({}); gauges report NaN until the next refresh",
                    failure.getClass().getSimpleName());
        }
        return snapshot;
    }
}
