package com.projectalice.backend.audit.infrastructure;

import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeStreamRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeStreamResponse;
import software.amazon.awssdk.services.dynamodb.model.ExpiredIteratorException;
import software.amazon.awssdk.services.dynamodb.model.GetRecordsRequest;
import software.amazon.awssdk.services.dynamodb.model.GetShardIteratorRequest;
import software.amazon.awssdk.services.dynamodb.model.GetShardIteratorResponse;
import software.amazon.awssdk.services.dynamodb.model.Record;
import software.amazon.awssdk.services.dynamodb.model.ShardIteratorType;
import software.amazon.awssdk.services.dynamodb.model.StreamViewType;

/**
 * In-process DynamoDB Streams subscriber for the resident Spring Worker.
 * Stream iterators are process-local; the five-minute Outbox polling scheduler
 * remains the durable recovery path after restarts or stream retention expiry.
 */
public final class AuditOutboxStreamsRuntime implements SmartLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(AuditOutboxStreamsRuntime.class);
    private static final long POLL_DELAY_MILLIS = 1_000;
    private static final long SHARD_REFRESH_MILLIS = 30_000;
    private static final long SHUTDOWN_WAIT_SECONDS = 30;
    private static final int RECORDS_PER_READ = 100;

    private final DynamoDbClient dynamoDb;
    private final DynamoDbStreamsClient streams;
    private final String tableName;
    private final AuditOutboxStreamsConsumer consumer;
    private final Clock clock;
    private final boolean enabled;
    private final ScheduledExecutorService executor;
    private final LongSupplier nanoTime;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Map<String, String> shardIterators = new HashMap<>();
    private final Set<String> closedShards = new HashSet<>();
    private final Map<String, software.amazon.awssdk.services.dynamodb.model.Shard> knownShards = new HashMap<>();
    private final Map<String, RetryState> shardRetries = new HashMap<>();
    private volatile ScheduledFuture<?> task;
    private String streamArn;
    private long lastShardRefreshNanos;
    private long discoveryRetryAtNanos;
    private int discoveryFailures;

    public AuditOutboxStreamsRuntime(DynamoDbClient dynamoDb, DynamoDbStreamsClient streams,
            String tableName, AuditOutboxStreamsConsumer consumer, Clock clock, boolean enabled) {
        this(dynamoDb, streams, tableName, consumer, clock, enabled,
                Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "audit-outbox-streams");
                    thread.setDaemon(true);
                    return thread;
                }), System::nanoTime);
    }

    AuditOutboxStreamsRuntime(DynamoDbClient dynamoDb, DynamoDbStreamsClient streams,
            String tableName, AuditOutboxStreamsConsumer consumer, Clock clock, boolean enabled,
            ScheduledExecutorService executor) {
        this(dynamoDb, streams, tableName, consumer, clock, enabled, executor, System::nanoTime);
    }

    AuditOutboxStreamsRuntime(DynamoDbClient dynamoDb, DynamoDbStreamsClient streams,
            String tableName, AuditOutboxStreamsConsumer consumer, Clock clock, boolean enabled,
            ScheduledExecutorService executor, LongSupplier nanoTime) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb must not be null");
        this.streams = Objects.requireNonNull(streams, "streams must not be null");
        this.tableName = Objects.requireNonNull(tableName, "tableName must not be null");
        this.consumer = Objects.requireNonNull(consumer, "consumer must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.enabled = enabled;
        this.executor = Objects.requireNonNull(executor, "executor must not be null");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime must not be null");
    }

    @Override
    public synchronized void start() {
        if (!enabled) {
            LOGGER.info("Audit Outbox Streams subscriber is disabled");
            return;
        }
        if (!running.compareAndSet(false, true)) return;
        task = executor.scheduleWithFixedDelay(this::pollSafely, 0, POLL_DELAY_MILLIS,
                TimeUnit.MILLISECONDS);
        LOGGER.info("Audit Outbox Streams subscriber started; table={}", tableName);
    }

    private void pollSafely() {
        if (!running.get()) return;
        try {
            refreshShardsIfDue();
        } catch (RuntimeException exception) {
            scheduleDiscoveryRetry();
            LOGGER.error("Audit Outbox Streams shard discovery failed; existing shard readers continue", exception);
        }
        long now = nanoTime.getAsLong();
        for (String shardId : List.copyOf(shardIterators.keySet())) {
            if (!running.get()) return;
            RetryState retry = shardRetries.get(shardId);
            if (retry != null && now < retry.retryAtNanos()) continue;
            try {
                readShard(shardId);
                shardRetries.remove(shardId);
            } catch (RuntimeException exception) {
                scheduleShardRetry(shardId);
                LOGGER.error("Audit Outbox Streams shard read failed; shardId={}; iterator retained",
                        shardId, exception);
            }
        }
    }

    private void refreshShardsIfDue() {
        long now = nanoTime.getAsLong();
        if (now < discoveryRetryAtNanos) return;
        if (now - lastShardRefreshNanos < TimeUnit.MILLISECONDS.toNanos(SHARD_REFRESH_MILLIS)) return;

        DescribeTableResponse table = dynamoDb.describeTable(
                software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.builder()
                        .tableName(tableName).build());
        lastShardRefreshNanos = now;
        discoveryFailures = 0;
        discoveryRetryAtNanos = 0;
        var specification = table.table() == null ? null : table.table().streamSpecification();
        if (specification == null || !Boolean.TRUE.equals(specification.streamEnabled())
                || specification.streamViewType() != StreamViewType.NEW_IMAGE) {
            LOGGER.error("Audit Outbox Streams requires an enabled NEW_IMAGE stream; table={}", tableName);
            shardIterators.clear();
            knownShards.clear();
            closedShards.clear();
            return;
        }
        String discoveredArn = table.table().latestStreamArn();
        if (discoveredArn == null || discoveredArn.isBlank()) {
            LOGGER.warn("Audit Outbox Streams is enabled but the coordination table has no active stream; table={}",
                    tableName);
            return;
        }
        if (!discoveredArn.equals(streamArn)) {
            streamArn = discoveredArn;
            shardIterators.clear();
            knownShards.clear();
            closedShards.clear();
            shardRetries.clear();
            LOGGER.info("Audit Outbox Streams ARN discovered; table={}", tableName);
        }

        String startShardId = null;
        do {
            DescribeStreamRequest.Builder request = DescribeStreamRequest.builder()
                    .streamArn(streamArn).limit(100);
            if (startShardId != null) request.exclusiveStartShardId(startShardId);
            DescribeStreamResponse response = streams.describeStream(request.build());
            var description = response.streamDescription();
            if (description == null) return;
            for (var shard : description.shards()) {
                if (shard.shardId() != null) knownShards.put(shard.shardId(), shard);
            }
            startShardId = description.lastEvaluatedShardId();
        } while (startShardId != null);
        startEligibleShards();
    }

    private void startEligibleShards() {
        for (var shard : knownShards.values()) {
            String shardId = shard.shardId();
            if (shardIterators.containsKey(shardId) || closedShards.contains(shardId)
                    || !parentsComplete(shard)) continue;
            GetShardIteratorResponse iterator = streams.getShardIterator(GetShardIteratorRequest.builder()
                    .streamArn(streamArn).shardId(shardId)
                    .shardIteratorType(ShardIteratorType.TRIM_HORIZON).build());
            if (iterator.shardIterator() != null) shardIterators.put(shardId, iterator.shardIterator());
        }
    }

    private boolean parentsComplete(software.amazon.awssdk.services.dynamodb.model.Shard shard) {
        String parent = shard.parentShardId();
        return parent == null || closedShards.contains(parent);
    }

    private void scheduleDiscoveryRetry() {
        discoveryFailures = Math.min(discoveryFailures + 1, 6);
        long delayMillis = Math.min(30_000L, 1_000L << (discoveryFailures - 1));
        discoveryRetryAtNanos = nanoTime.getAsLong() + TimeUnit.MILLISECONDS.toNanos(delayMillis);
    }

    private void scheduleShardRetry(String shardId) {
        RetryState previous = shardRetries.get(shardId);
        int failures = previous == null ? 1 : Math.min(previous.failures() + 1, 6);
        long delayMillis = Math.min(30_000L, 1_000L << (failures - 1));
        shardRetries.put(shardId, new RetryState(failures,
                nanoTime.getAsLong() + TimeUnit.MILLISECONDS.toNanos(delayMillis)));
    }

    private void readShard(String shardId) {
        String iterator = shardIterators.get(shardId);
        if (iterator == null) return;
        final software.amazon.awssdk.services.dynamodb.model.GetRecordsResponse response;
        try {
            response = streams.getRecords(GetRecordsRequest.builder()
                    .shardIterator(iterator).limit(RECORDS_PER_READ).build());
        } catch (ExpiredIteratorException expired) {
            resetIterator(shardId, ShardIteratorType.TRIM_HORIZON);
            LOGGER.warn("Audit Outbox Streams iterator expired; restarting shard from retained stream history; shardId={}",
                    shardId);
            return;
        } catch (software.amazon.awssdk.services.dynamodb.model.TrimmedDataAccessException trimmed) {
            resetIterator(shardId, ShardIteratorType.LATEST);
            LOGGER.error("Audit Outbox Streams shard history was trimmed; polling fallback must recover missed items; shardId={}",
                    shardId, trimmed);
            return;
        }

        // Advance the in-memory checkpoint only after every record in the batch was handled.
        // If a record fails, the same batch is retried; previously handled records are idempotent
        // because they re-enter the normal conditional Claim/Fencing path.
        for (Record record : response.records()) {
            if (!running.get()) return;
            String eventName = record.eventName() == null ? "UNKNOWN" : record.eventName().toString();
            Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue> image =
                    record.dynamodb() == null ? null : record.dynamodb().newImage();
            consumer.processRecord(eventName, image, clock.instant());
        }

        String nextIterator = response.nextShardIterator();
        if (nextIterator == null) {
            shardIterators.remove(shardId);
            closedShards.add(shardId);
            startEligibleShards();
        }
        else shardIterators.put(shardId, nextIterator);
    }

    private record RetryState(int failures, long retryAtNanos) {}

    private void resetIterator(String shardId, ShardIteratorType type) {
        GetShardIteratorResponse refreshed = streams.getShardIterator(GetShardIteratorRequest.builder()
                .streamArn(streamArn).shardId(shardId).shardIteratorType(type).build());
        if (refreshed.shardIterator() == null) {
            shardIterators.remove(shardId);
            closedShards.add(shardId);
        } else {
            shardIterators.put(shardId, refreshed.shardIterator());
        }
    }

    @Override
    public synchronized void stop(Runnable callback) {
        Objects.requireNonNull(callback, "callback must not be null");
        running.set(false);
        ScheduledFuture<?> current = task;
        if (current != null) current.cancel(false);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("Audit Outbox Streams subscriber did not stop within shutdown wait; interrupting");
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            callback.run();
            LOGGER.info("Audit Outbox Streams subscriber stopped; table={}", tableName);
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
        // Start before polling; stop after polling so the fallback remains available during drain.
        return Integer.MAX_VALUE - 1;
    }
}
