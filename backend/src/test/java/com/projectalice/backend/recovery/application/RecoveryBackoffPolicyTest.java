package com.projectalice.backend.recovery.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RecoveryBackoffPolicyTest {

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void firstRetryUsesEqualJitterWithinInitialFiveSecondCeiling() {
        assertEquals(Duration.ofMillis(2500), decide(START, 0, false, 0.0).waitBeforeRetry().orElseThrow());
        assertEquals(Duration.ofNanos(4_999_997_500L), decide(START, 0, false, 0.999999).waitBeforeRetry().orElseThrow());
    }

    @Test
    void successiveRetriesDoubleTheCeilingUntilSixtySecondCap() {
        assertEquals(Duration.ofSeconds(5), decide(START, 1, false, 0.0).waitBeforeRetry().orElseThrow());
        assertEquals(Duration.ofSeconds(10), decide(START, 2, false, 0.0).waitBeforeRetry().orElseThrow());
        assertEquals(Duration.ofSeconds(20), decide(START, 3, false, 0.0).waitBeforeRetry().orElseThrow());
        assertEquals(Duration.ofSeconds(30), decide(START, 4, false, 0.0).waitBeforeRetry().orElseThrow());
        assertEquals(Duration.ofNanos(59_999_970_000L), decide(START, 4, false, 0.999999).waitBeforeRetry().orElseThrow());
    }

    @Test
    void stopsAfterFiveRecoveryWideRetriesWithoutDrawingRandomness() {
        var calls = new AtomicInteger();
        var policy = policy(START, () -> { calls.incrementAndGet(); return 0.5; });
        var decision = policy.decide(START, 5, RecoveryBackoffPolicy.FailureKind.TRANSIENT);
        assertEquals(RecoveryBackoffPolicy.Outcome.RETRY_LIMIT_REACHED, decision.outcome());
        assertEquals(0, calls.get());
    }

    @Test
    void permanentFailureStopsWithoutComputingDelay() {
        var calls = new AtomicInteger();
        var decision = policy(START, () -> { calls.incrementAndGet(); return 0.5; })
                .decide(START, 0, RecoveryBackoffPolicy.FailureKind.PERMANENT);
        assertEquals(RecoveryBackoffPolicy.Outcome.PERMANENT_FAILURE, decision.outcome());
        assertEquals(0, calls.get());
    }

    @Test
    void recoveryTimeoutBoundaryProducesUnknownDecisionWithoutRetry() {
        var calls = new AtomicInteger();
        var policy = new RecoveryBackoffPolicy(
                Clock.fixed(START.plus(Duration.ofMinutes(15)), ZoneOffset.UTC),
                () -> { calls.incrementAndGet(); return 0.5; });
        var decision = policy.decide(START, 0, RecoveryBackoffPolicy.FailureKind.TRANSIENT);
        assertEquals(RecoveryBackoffPolicy.Outcome.TIMED_OUT, decision.outcome());
        assertEquals(0, calls.get());
    }

    @Test
    void rejectsInvalidRetryCountFutureStartAndRandomSample() {
        var policy = policy(START, () -> 1.0);
        assertThrows(IllegalArgumentException.class,
                () -> policy.decide(START, -1, RecoveryBackoffPolicy.FailureKind.TRANSIENT));
        assertThrows(IllegalArgumentException.class,
                () -> policy.decide(START, 6, RecoveryBackoffPolicy.FailureKind.TRANSIENT));
        assertThrows(IllegalArgumentException.class,
                () -> policy.decide(START.plusSeconds(1), 0, RecoveryBackoffPolicy.FailureKind.TRANSIENT));
        assertThrows(IllegalArgumentException.class,
                () -> policy.decide(START, 0, RecoveryBackoffPolicy.FailureKind.TRANSIENT));
    }

    private static RecoveryBackoffPolicy.Decision decide(Instant started, int retries, boolean permanent, double sample) {
        return policy(started, () -> sample).decide(started, retries,
                permanent ? RecoveryBackoffPolicy.FailureKind.PERMANENT : RecoveryBackoffPolicy.FailureKind.TRANSIENT);
    }

    private static RecoveryBackoffPolicy policy(Instant now, java.util.function.DoubleSupplier random) {
        return new RecoveryBackoffPolicy(Clock.fixed(now, ZoneOffset.UTC), random);
    }
}
