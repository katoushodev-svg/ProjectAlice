package com.projectalice.backend.audit.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditOutboxWorker;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AuditOutboxPollingSchedulerTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void schedulesImmediateFirstPollThenAtFiveMinuteFixedDelay() {
        var worker = mock(AuditOutboxWorker.class);
        when(worker.workerInstanceId()).thenReturn("worker-instance");
        when(worker.processAllShards("worker-instance", CLOCK.millis())).thenReturn(2);
        var executor = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = mock(ScheduledFuture.class);
        AtomicReference<Runnable> task = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    task.set(invocation.getArgument(0));
                    return future;
                });
        var scheduler = new AuditOutboxPollingScheduler(worker, CLOCK, executor);

        scheduler.start();
        task.get().run();

        verify(executor).scheduleWithFixedDelay(any(Runnable.class),
                org.mockito.ArgumentMatchers.eq(0L), org.mockito.ArgumentMatchers.eq(300_000L),
                org.mockito.ArgumentMatchers.eq(TimeUnit.MILLISECONDS));
        verify(worker).processAllShards("worker-instance", CLOCK.millis());
        assertTrue(scheduler.isRunning());
    }

    @Test
    void skipsConcurrentInvocationAndContinuesAfterWorkerException() throws Exception {
        var worker = mock(AuditOutboxWorker.class);
        when(worker.workerInstanceId()).thenReturn("worker-instance");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return 0;
        }).doThrow(new IllegalStateException("worker failure"))
                .doReturn(1)
                .when(worker).processAllShards("worker-instance", CLOCK.millis());
        var executor = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = mock(ScheduledFuture.class);
        AtomicReference<Runnable> task = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    task.set(invocation.getArgument(0));
                    return future;
                });
        var scheduler = new AuditOutboxPollingScheduler(worker, CLOCK, executor);
        scheduler.start();

        Thread first = new Thread(task.get());
        first.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        task.get().run(); // a delayed/duplicate trigger while the first poll is active is skipped
        release.countDown();
        first.join(5_000);
        task.get().run(); // exception is contained; a later poll still runs
        task.get().run();

        verify(worker, org.mockito.Mockito.times(3))
                .processAllShards("worker-instance", CLOCK.millis());
        assertFalse(first.isAlive());
    }

    @Test
    void stopCancelsFutureRunsAndWaitsForCurrentSchedulerTask() throws Exception {
        var worker = mock(AuditOutboxWorker.class);
        when(worker.workerInstanceId()).thenReturn("worker-instance");
        var executor = mock(ScheduledExecutorService.class);
        when(executor.awaitTermination(30L, TimeUnit.SECONDS)).thenReturn(true);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = mock(ScheduledFuture.class);
        AtomicReference<Runnable> task = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    task.set(invocation.getArgument(0));
                    return future;
                });
        var scheduler = new AuditOutboxPollingScheduler(worker, CLOCK, executor);
        scheduler.start();
        AtomicReference<Boolean> callbackCalled = new AtomicReference<>(false);

        scheduler.stop(() -> callbackCalled.set(true));
        task.get().run();

        assertFalse(scheduler.isRunning());
        assertTrue(callbackCalled.get());
        verify(future).cancel(false);
        verify(executor).shutdown();
        verify(executor).awaitTermination(30L, TimeUnit.SECONDS);
        verify(worker, never()).processAllShards(any(String.class), org.mockito.ArgumentMatchers.anyLong());
    }
}
