package com.projectalice.backend.recovery.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projectalice.backend.recovery.application.port.out.DistributedLockRepository;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DistributedLockServiceTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void waitsForContentionButReturnsOnlyAfterTheStoreGrantsTheLock() {
        var clock = new MutableClock(START);
        var calls = new AtomicInteger();
        var store = new EmptyRepository() {
            @Override public Optional<DistributedLockLease> tryAcquire(
                    String user, String owner, DistributedLockLease.Priority priority, Instant now) {
                if (calls.incrementAndGet() == 3) return Optional.of(lease(user, owner, now));
                return Optional.empty();
            }
        };
        var service = new DistributedLockService(store, clock, duration -> clock.advance(duration));

        var result = service.acquire("user-1", "worker-1", DistributedLockLease.Priority.NORMAL);

        assertTrue(result.isPresent());
        assertEquals(3, calls.get());
        assertEquals(START.plusMillis(500), clock.instant());
    }

    @Test
    void recoveryRequestsPriorityBeforeWaitingAndCancelsItWhenTheWaitLimitExpires() {
        var clock = new MutableClock(START);
        var events = new StringBuilder();
        var store = new EmptyRepository() {
            @Override public boolean requestRecoveryPriority(String user, String owner, Instant until, Instant now) {
                events.append('P');
                return true;
            }
            @Override public Optional<DistributedLockLease> tryAcquire(
                    String user, String owner, DistributedLockLease.Priority priority, Instant now) {
                events.append('A');
                return Optional.empty();
            }
            @Override public void cancelRecoveryPriority(String user, String owner) { events.append('C'); }
        };
        var service = new DistributedLockService(store, clock, clock::advance);

        assertTrue(service.acquire("user-1", "recovery-1", DistributedLockLease.Priority.RECOVERY).isEmpty());
        assertTrue(events.toString().startsWith("PA"));
        assertTrue(events.toString().endsWith("C"));
        assertEquals(START.plusSeconds(30), clock.instant());
    }

    @Test
    void usesTheAcceptedLeaseRenewalAndWaitBounds() {
        assertEquals(Duration.ofSeconds(60), DistributedLockService.LEASE);
        assertEquals(Duration.ofSeconds(20), DistributedLockService.RENEW_INTERVAL);
        assertEquals(Duration.ofSeconds(30), DistributedLockService.MAX_WAIT);
    }

    @Test
    void openedSessionSchedulesRenewalEveryTwentySecondsAndReleasesTheLatestLease() {
        var repository = mock(DistributedLockRepository.class);
        var scheduler = mock(ScheduledExecutorService.class);
        var task = new AtomicReference<Runnable>();
        var initial = lease("user-1", "worker-1", START);
        var renewed = new DistributedLockLease("user-1", "worker-1", BigInteger.ONE,
                START.plusSeconds(80), DistributedLockLease.Priority.NORMAL);
        when(repository.tryAcquire("user-1", "worker-1", DistributedLockLease.Priority.NORMAL, START))
                .thenReturn(Optional.of(initial));
        when(repository.isCurrentOwner(initial, START)).thenReturn(true);
        when(repository.isCurrentOwner(renewed, START)).thenReturn(true);
        when(repository.renew(initial, START)).thenReturn(Optional.of(renewed));
        when(repository.release(renewed)).thenReturn(true);
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), eq(20L), eq(20L), eq(TimeUnit.SECONDS)))
                .thenAnswer(invocation -> {
                    task.set(invocation.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        var service = new DistributedLockService(repository, Clock.fixed(START, ZoneId.of("UTC")), scheduler);

        try (var session = service.open("user-1", "worker-1", DistributedLockLease.Priority.NORMAL).orElseThrow()) {
            assertEquals(initial, session.currentLease());
            task.get().run();
            assertEquals(renewed, session.currentLease());
        }

        verify(repository).renew(initial, START);
        verify(repository).release(renewed);
    }

    private static DistributedLockLease lease(String user, String owner, Instant now) {
        return new DistributedLockLease(user, owner, BigInteger.ONE, now.plusSeconds(60),
                DistributedLockLease.Priority.NORMAL);
    }

    private static class EmptyRepository implements DistributedLockRepository {
        @Override public boolean requestRecoveryPriority(String user, String owner, Instant until, Instant now) { return false; }
        @Override public void cancelRecoveryPriority(String user, String owner) { }
        @Override public Optional<DistributedLockLease> tryAcquire(
                String user, String owner, DistributedLockLease.Priority priority, Instant now) { return Optional.empty(); }
        @Override public Optional<DistributedLockLease> renew(DistributedLockLease lease, Instant now) { return Optional.empty(); }
        @Override public boolean release(DistributedLockLease lease) { return false; }
        @Override public boolean isCurrentOwner(DistributedLockLease lease, Instant now) { return false; }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        MutableClock(Instant initial) { now = new AtomicReference<>(initial); }
        void advance(Duration duration) { now.updateAndGet(current -> current.plus(duration)); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    }
}
