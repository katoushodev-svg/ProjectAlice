package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AuditBackoffPolicyTest {

    private static final Instant FAILURE_TIME = Instant.parse("2026-11-29T12:34:56.123456789Z");
    private static final Clock CLOCK = Clock.fixed(FAILURE_TIME, ZoneOffset.UTC);

    @Test
    void allRetrySlotsIncludeHalfOfTheirCeilings() {
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> 0.0);
        long[] ceilingsSeconds = {5, 10, 20, 40, 60};

        for (int consumed = 0; consumed < ceilingsSeconds.length; consumed++) {
            assertEquals(FAILURE_TIME.plusNanos(Duration.ofSeconds(ceilingsSeconds[consumed]).toNanos() / 2),
                    policy.nextRetryAt(consumed).orElseThrow());
        }
    }

    @Test
    void allRetrySlotsExcludeTheirCeilingsEvenAtLargestValidSample() {
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> Math.nextDown(1.0));
        long[] ceilingsSeconds = {5, 10, 20, 40, 60};

        for (int consumed = 0; consumed < ceilingsSeconds.length; consumed++) {
            Duration delay = Duration.between(FAILURE_TIME, policy.nextRetryAt(consumed).orElseThrow());
            Duration ceiling = Duration.ofSeconds(ceilingsSeconds[consumed]);
            assertTrue(delay.compareTo(ceiling.dividedBy(2)) >= 0);
            assertTrue(delay.compareTo(ceiling) < 0);
        }
    }

    @Test
    void usesCapturedFailureTimeRatherThanCurrentClock() {
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> 0.5);
        Instant earlierFailure = FAILURE_TIME.minusSeconds(100);

        assertEquals(earlierFailure.plusMillis(7500), policy.nextRetryAt(earlierFailure, 1).orElseThrow());
    }

    @Test
    void exhaustedRetrySlotsDoNotReadClockOrRandom() {
        AtomicInteger randomCalls = new AtomicInteger();
        Clock forbiddenClock = new Clock() {
            @Override
            public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override
            public Clock withZone(java.time.ZoneId zone) { throw new AssertionError("clock used"); }
            @Override
            public Instant instant() { throw new AssertionError("clock used"); }
        };
        AuditBackoffPolicy policy = new AuditBackoffPolicy(forbiddenClock, () -> {
            randomCalls.incrementAndGet();
            return 0.0;
        });

        assertFalse(policy.nextRetryAt(5).isPresent());
        assertFalse(policy.nextRetryAt(FAILURE_TIME, 5).isPresent());
        assertEquals(0, randomCalls.get());
    }

    @Test
    void rejectsInvalidCountsWithoutSampling() {
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> {
            throw new AssertionError("random used");
        });
        for (int consumed : new int[] {Integer.MIN_VALUE, -1, 6, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> policy.nextRetryAt(consumed));
            assertThrows(IllegalArgumentException.class, () -> policy.nextRetryAt(FAILURE_TIME, consumed));
        }
    }

    @Test
    void rejectsInvalidRandomSamples() {
        for (double sample : new double[] {-0.1, 1.0, 2.0, Double.NaN,
                Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> sample);
            assertThrows(IllegalArgumentException.class, () -> policy.nextRetryAt(0));
        }
    }

    @Test
    void samplesOncePerCalculation() {
        AtomicInteger calls = new AtomicInteger();
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> {
            calls.incrementAndGet();
            return 0.5;
        });

        assertEquals(FAILURE_TIME.plusMillis(3750), policy.nextRetryAt(0).orElseThrow());
        assertEquals(1, calls.get());
    }

    @Test
    void rejectsNullInputsAndTimestampOverflow() {
        assertThrows(NullPointerException.class, () -> new AuditBackoffPolicy(null, () -> 0.0));
        assertThrows(NullPointerException.class, () -> new AuditBackoffPolicy(CLOCK, null));
        AuditBackoffPolicy policy = new AuditBackoffPolicy(CLOCK, () -> 0.0);
        assertThrows(NullPointerException.class, () -> policy.nextRetryAt(null, 0));
        assertThrows(DateTimeException.class, () -> policy.nextRetryAt(Instant.MAX, 0));
    }
}