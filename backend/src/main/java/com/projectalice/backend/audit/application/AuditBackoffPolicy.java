package com.projectalice.backend.audit.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;

/** Calculates the audit delivery retry time; it does not schedule or classify failures. */
public final class AuditBackoffPolicy {

    public static final int MAX_RETRIES = 5;
    private static final long INITIAL_CEILING_NANOS = Duration.ofSeconds(5).toNanos();
    private static final long MAX_CEILING_NANOS = Duration.ofSeconds(60).toNanos();

    private final Clock clock;
    private final DoubleSupplier randomUnit;

    public AuditBackoffPolicy(Clock clock, DoubleSupplier randomUnit) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.randomUnit = Objects.requireNonNull(randomUnit, "randomUnit must not be null");
    }

    /** Captures the failure time from the injected clock when the decision is made. */
    public Optional<Instant> nextRetryAt(int consumedRetries) {
        validateConsumedRetries(consumedRetries);
        if (consumedRetries == MAX_RETRIES) {
            return Optional.empty();
        }
        return nextRetryAt(clock.instant(), consumedRetries);
    }

    /**
     * Calculates once from a previously captured, confirmed failure time. Zero consumed
     * retries selects the first slot; five means no further retry. The caller must retain
     * the result rather than redraw for the same failure.
     */
    public Optional<Instant> nextRetryAt(Instant failureTime, int consumedRetries) {
        Objects.requireNonNull(failureTime, "failureTime must not be null");
        validateConsumedRetries(consumedRetries);
        if (consumedRetries == MAX_RETRIES) {
            return Optional.empty();
        }

        double sample = randomUnit.getAsDouble();
        if (!Double.isFinite(sample) || sample < 0.0 || sample >= 1.0) {
            throw new IllegalArgumentException("randomUnit must return a value in [0, 1)");
        }

        // The validated exponent is at most four, so the shift cannot overflow.
        long ceilingNanos = Math.min(MAX_CEILING_NANOS, INITIAL_CEILING_NANOS << consumedRetries);
        long halfNanos = ceilingNanos / 2;
        long jitterNanos = Math.min((long) (sample * halfNanos), halfNanos - 1);
        return Optional.of(failureTime.plusNanos(halfNanos + jitterNanos));
    }

    private static void validateConsumedRetries(int consumedRetries) {
        if (consumedRetries < 0 || consumedRetries > MAX_RETRIES) {
            throw new IllegalArgumentException("consumedRetries must be between 0 and " + MAX_RETRIES);
        }
    }
}