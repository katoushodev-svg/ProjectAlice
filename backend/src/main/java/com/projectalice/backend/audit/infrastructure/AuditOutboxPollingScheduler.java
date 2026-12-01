package com.projectalice.backend.audit.infrastructure;

import com.projectalice.backend.audit.application.AuditOutboxWorker;
import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/** Runtime lifecycle for the five-minute Audit Outbox polling fallback. */
public final class AuditOutboxPollingScheduler implements SmartLifecycle {
    public static final long POLLING_INTERVAL_MILLIS = 5 * 60 * 1000L;
    public static final long INITIAL_DELAY_MILLIS = 0L;
    private static final long SHUTDOWN_WAIT_SECONDS = 30L;
    private static final Logger LOGGER = LoggerFactory.getLogger(AuditOutboxPollingScheduler.class);

    private final AuditOutboxWorker worker;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean polling = new AtomicBoolean();
    private volatile ScheduledFuture<?> scheduledTask;

    public AuditOutboxPollingScheduler(AuditOutboxWorker worker, Clock clock,
            ScheduledExecutorService scheduler) {
        this.worker = Objects.requireNonNull(worker, "worker must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
    }

    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) return;
        scheduledTask = scheduler.scheduleWithFixedDelay(this::pollSafely,
                INITIAL_DELAY_MILLIS, POLLING_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        LOGGER.info("Audit Outbox polling scheduler started; intervalMs={}, initialDelayMs={}",
                POLLING_INTERVAL_MILLIS, INITIAL_DELAY_MILLIS);
    }

    private void pollSafely() {
        if (!running.get() || !polling.compareAndSet(false, true)) return;
        long startedAt = System.nanoTime();
        LOGGER.info("Audit Outbox polling started");
        try {
            int delivered = worker.processAllShards(worker.workerInstanceId(), clock.millis());
            LOGGER.info("Audit Outbox polling finished; delivered={}, elapsedMs={}", delivered,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        } catch (RuntimeException exception) {
            LOGGER.error("Audit Outbox polling failed; next scheduled run remains enabled", exception);
        } finally {
            polling.set(false);
        }
    }

    @Override
    public synchronized void stop(Runnable callback) {
        Objects.requireNonNull(callback, "callback must not be null");
        running.set(false);
        ScheduledFuture<?> task = scheduledTask;
        if (task != null) task.cancel(false);
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("Audit Outbox polling did not finish within shutdown wait; interrupting scheduler");
                scheduler.shutdownNow();
            }
        } catch (InterruptedException exception) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            callback.run();
        }
    }

    @Override
    public void stop() {
        stop(() -> {});
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
