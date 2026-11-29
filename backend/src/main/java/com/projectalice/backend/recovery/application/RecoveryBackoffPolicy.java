package com.projectalice.backend.recovery.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;

/** Pure decision policy for the bounded recovery retry schedule (Phase 2 R-05). */
public final class RecoveryBackoffPolicy {

    public static final Duration INITIAL_WAIT = Duration.ofSeconds(5);
    public static final Duration MAX_WAIT = Duration.ofSeconds(60);
    public static final int MAX_RETRIES = 5;
    public static final Duration RECOVERY_TIMEOUT = Duration.ofMinutes(15);

    private final Clock clock;
    private final DoubleSupplier randomUnit;

    public RecoveryBackoffPolicy(Clock clock, DoubleSupplier randomUnit) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.randomUnit = Objects.requireNonNull(randomUnit, "randomUnit must not be null");
    }

    /**
     * completedRetries is the number of recovery retries already performed. Zero
     * therefore decides the delay for the first retry. The 5-second initial value
     * is the exponential ceiling; equal jitter returns a value in [ceiling/2, ceiling).
     */
    public Decision decide(Instant recoveryStartedAt, int completedRetries, FailureKind failureKind) {
        Objects.requireNonNull(recoveryStartedAt, "recoveryStartedAt must not be null");
        Objects.requireNonNull(failureKind, "failureKind must not be null");
        if (completedRetries < 0 || completedRetries > MAX_RETRIES) {
            throw new IllegalArgumentException("completedRetries must be between 0 and " + MAX_RETRIES);
        }

        Instant now = clock.instant();
        if (recoveryStartedAt.isAfter(now)) {
            throw new IllegalArgumentException("recoveryStartedAt must not be in the future");
        }
        if (Duration.between(recoveryStartedAt, now).compareTo(RECOVERY_TIMEOUT) >= 0) {
            return Decision.stop(Outcome.TIMED_OUT);
        }
        if (failureKind == FailureKind.PERMANENT) {
            return Decision.stop(Outcome.PERMANENT_FAILURE);
        }
        if (completedRetries == MAX_RETRIES) {
            return Decision.stop(Outcome.RETRY_LIMIT_REACHED);
        }

        double sample = randomUnit.getAsDouble();
        if (!Double.isFinite(sample) || sample < 0.0 || sample >= 1.0) {
            throw new IllegalArgumentException("randomUnit must return a value in [0, 1)");
        }

        int retryOrdinal = completedRetries + 1;
        long ceilingSeconds = Math.min(MAX_WAIT.toSeconds(), INITIAL_WAIT.toSeconds() << (retryOrdinal - 1));
        long ceilingNanos = Duration.ofSeconds(ceilingSeconds).toNanos();
        long halfNanos = ceilingNanos / 2;
        long jitterNanos = (long) (sample * (ceilingNanos - halfNanos));
        return Decision.retry(Duration.ofNanos(halfNanos + jitterNanos));
    }

    public enum FailureKind { TRANSIENT, PERMANENT }

    public enum Outcome { RETRY, PERMANENT_FAILURE, RETRY_LIMIT_REACHED, TIMED_OUT }

    public record Decision(Outcome outcome, Optional<Duration> waitBeforeRetry) {
        public Decision {
            Objects.requireNonNull(outcome, "outcome must not be null");
            waitBeforeRetry = Objects.requireNonNull(waitBeforeRetry, "waitBeforeRetry must not be null");
            if ((outcome == Outcome.RETRY) != waitBeforeRetry.isPresent()) {
                throw new IllegalArgumentException("only RETRY decisions have a wait duration");
            }
        }

        private static Decision retry(Duration wait) {
            return new Decision(Outcome.RETRY, Optional.of(wait));
        }

        private static Decision stop(Outcome outcome) {
            return new Decision(outcome, Optional.empty());
        }
    }
}
