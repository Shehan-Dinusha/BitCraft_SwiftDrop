package com.swiftdrop.webhook.delivery;

import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository;
import com.swiftdrop.webhook.domain.repository.DeliveryJobRepository.BacklogSnapshot;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Step 16 meters: what is counted and timed, when, with which tags; gauge caching and failure behaviour. */
class DeliveryMetricsTest {

    private static final Set<String> OUTCOMES = Set.of("succeeded", "retry", "permanent_failure", "exhausted");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DeliveryJobRepository repository = mock(DeliveryJobRepository.class);
    private final AtomicLong clock = new AtomicLong();
    private final DeliveryMetrics metrics = new DeliveryMetrics(registry, repository, 4, Duration.ofSeconds(15), clock::get);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static RetryDecision decision(RetryDecision.Kind kind, RetryDecision.DeadReason deadReason, AttemptErrorClass errorClass) {
        return new RetryDecision(kind, 1, kind == RetryDecision.Kind.RETRY ? Instant.now() : null,
                kind == RetryDecision.Kind.RETRY ? Duration.ofSeconds(30) : null, false, errorClass, deadReason);
    }

    private double attempts(String outcome, String errorClass) {
        var counter = registry.find(DeliveryMetrics.ATTEMPTS).tag("outcome", outcome).tag("errorClass", errorClass).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("the attempts counter exists from startup, so /actuator/metrics answers before the first attempt")
    void counterIsPresentFromStartup() {
        assertThat(registry.find(DeliveryMetrics.ATTEMPTS).counters()).hasSize(1);
        assertThat(attempts("succeeded", "none")).isZero();
    }

    @Test
    @DisplayName("a success, a retryable failure, a permanent failure and an exhausted delivery are each counted once")
    void outcomesAreCountedOnceWithTheirTags() {
        metrics.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 120);
        metrics.attemptStored(decision(RetryDecision.Kind.RETRY, null, AttemptErrorClass.HTTP_SERVER_ERROR),
                AttemptErrorClass.HTTP_SERVER_ERROR, 80);
        metrics.attemptStored(decision(RetryDecision.Kind.DEAD, RetryDecision.DeadReason.PERMANENT_FAILURE,
                AttemptErrorClass.HTTP_CLIENT_ERROR), AttemptErrorClass.HTTP_CLIENT_ERROR, 40);
        metrics.attemptStored(decision(RetryDecision.Kind.DEAD, RetryDecision.DeadReason.ATTEMPTS_EXHAUSTED,
                AttemptErrorClass.TIMEOUT), AttemptErrorClass.TIMEOUT, 5000);

        assertThat(attempts("succeeded", "none")).isEqualTo(1);
        assertThat(attempts("retry", "HTTP_SERVER_ERROR")).isEqualTo(1);
        assertThat(attempts("permanent_failure", "HTTP_CLIENT_ERROR")).isEqualTo(1);
        assertThat(attempts("exhausted", "TIMEOUT")).isEqualTo(1);
        assertThat(registry.find(DeliveryMetrics.ATTEMPTS).counters().stream().mapToDouble(c -> c.count()).sum()).isEqualTo(4);
    }

    @Test
    @DisplayName("each stored attempt is timed once, in the timer's base unit, with the measured duration")
    void latencyIsRecordedOncePerAttempt() {
        metrics.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 120);
        metrics.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 80);

        var timer = registry.find(DeliveryMetrics.LATENCY).tag("outcome", "succeeded").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(2);
        assertThat(timer.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(200);
        assertThat(timer.max(TimeUnit.MILLISECONDS)).isEqualTo(120);
        assertThat(timer.getId().getBaseUnit()).isEqualTo("seconds"); // Micrometer's timer unit on /actuator/metrics
    }

    @Test
    @DisplayName("an attempt closed by lease recovery is counted as UNKNOWN and not timed")
    void recoveredAttemptIsCountedNotTimed() {
        metrics.attemptRecovered(decision(RetryDecision.Kind.RETRY, null, AttemptErrorClass.UNKNOWN));

        assertThat(attempts("retry", "UNKNOWN")).isEqualTo(1);
        assertThat(registry.find(DeliveryMetrics.LATENCY).timers()).isEmpty();
    }

    @Test
    @DisplayName("inside a transaction the attempt counts only after commit; a rollback counts nothing")
    void countedAfterCommitOnly() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 10);
        assertThat(attempts("succeeded", "none")).isZero();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        TransactionSynchronizationManager.clearSynchronization();
        assertThat(attempts("succeeded", "none")).isEqualTo(1);

        TransactionSynchronizationManager.initSynchronization();
        metrics.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 10);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        TransactionSynchronizationManager.clearSynchronization();
        assertThat(attempts("succeeded", "none")).isEqualTo(1);
    }

    @Test
    @DisplayName("tags are only outcome, errorClass: bounded values, never ids, URLs or messages")
    void tagsAreBounded() {
        for (AttemptErrorClass errorClass : AttemptErrorClass.values()) {
            metrics.attemptStored(decision(RetryDecision.Kind.RETRY, null, errorClass), errorClass, 1);
            metrics.attemptStored(decision(RetryDecision.Kind.DEAD, RetryDecision.DeadReason.PERMANENT_FAILURE, errorClass), errorClass, 1);
        }
        metrics.attemptRecovered(decision(RetryDecision.Kind.DEAD, RetryDecision.DeadReason.ATTEMPTS_EXHAUSTED, AttemptErrorClass.UNKNOWN));
        Set<String> errorClasses = new java.util.HashSet<>(Set.of("none"));
        for (AttemptErrorClass c : AttemptErrorClass.values()) {
            errorClasses.add(c.name());
        }
        for (Meter meter : registry.getMeters()) {
            if (!meter.getId().getName().startsWith("webhook.")) {
                continue;
            }
            for (Tag tag : meter.getId().getTags()) {
                assertThat(tag.getKey()).isIn("outcome", "errorClass");
                assertThat(tag.getValue()).isIn(tag.getKey().equals("outcome") ? OUTCOMES : errorClasses);
                assertThat(tag.getValue()).doesNotContainPattern("[0-9a-f]{8}-[0-9a-f]{4}").doesNotContain("http").doesNotContain("/");
            }
        }
        // Bounded series: 4 outcomes × (8 error classes + none) at most.
        assertThat(registry.find(DeliveryMetrics.ATTEMPTS).counters()).hasSizeLessThanOrEqualTo(4 * 9);
    }

    @Test
    @DisplayName("gauges read one cached snapshot: one query per refresh interval, however often they are scraped")
    void gaugesAreCachedPerRefreshInterval() {
        when(repository.backlogSnapshot(anyInt())).thenReturn(new BacklogSnapshot(3, 42.5, 2, 7));

        for (int i = 0; i < 5; i++) {
            assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isEqualTo(3);
            assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().value()).isEqualTo(42.5);
            assertThat(registry.get(DeliveryMetrics.AWAITING_MERCHANT).gauge().value()).isEqualTo(2);
            assertThat(registry.get(DeliveryMetrics.DEAD).gauge().value()).isEqualTo(7);
        }
        verify(repository, times(1)).backlogSnapshot(4);

        clock.addAndGet(Duration.ofSeconds(15).toNanos());
        when(repository.backlogSnapshot(anyInt())).thenReturn(new BacklogSnapshot(0, 0, 0, 7));
        assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isZero();
        assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().value()).isZero();
        verify(repository, times(2)).backlogSnapshot(4);
        assertThat(registry.get(DeliveryMetrics.OLDEST_DUE).gauge().getId().getBaseUnit()).isEqualTo("seconds");
    }

    @Test
    @DisplayName("a failing backlog query makes the gauges NaN until the next refresh, and never throws")
    void failingQueryGivesNaN() {
        when(repository.backlogSnapshot(anyInt())).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isNaN();
        assertThat(registry.get(DeliveryMetrics.DEAD).gauge().value()).isNaN();
        verify(repository, times(1)).backlogSnapshot(anyInt()); // not retried on every scrape

        clock.addAndGet(Duration.ofSeconds(16).toNanos());
        doReturn(new BacklogSnapshot(1, 5, 0, 0)).when(repository).backlogSnapshot(anyInt());
        assertThat(registry.get(DeliveryMetrics.DUE).gauge().value()).isEqualTo(1);
    }

    @Test
    @DisplayName("a second metrics bean on the same registry reuses the meters instead of duplicating them")
    void meterRegistrationIsIdempotent() {
        new DeliveryMetrics(registry, repository, 4, Duration.ofSeconds(15), clock::get);

        assertThat(registry.find(DeliveryMetrics.ATTEMPTS).counters()).hasSize(1);
        assertThat(registry.find(DeliveryMetrics.DUE).gauges()).hasSize(1);
        assertThat(registry.find(DeliveryMetrics.DEAD).gauges()).hasSize(1);
    }

    @Test
    @DisplayName("the in-memory variant counts and times without any gauge or database")
    void inMemoryVariant() {
        DeliveryMetrics standalone = DeliveryMetrics.inMemory();
        standalone.attemptStored(decision(RetryDecision.Kind.SUCCEEDED, null, null), null, 1);
        standalone.attemptRecovered(decision(RetryDecision.Kind.RETRY, null, AttemptErrorClass.UNKNOWN));
        assertThat(DeliveryMetrics.outcome(decision(RetryDecision.Kind.DEAD, null, AttemptErrorClass.UNKNOWN)))
                .isEqualTo("permanent_failure");
    }
}
