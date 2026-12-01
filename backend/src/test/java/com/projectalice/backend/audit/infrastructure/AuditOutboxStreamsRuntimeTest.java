package com.projectalice.backend.audit.infrastructure;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.inOrder;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.AuditOutboxWorker;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DescribeStreamRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeStreamResponse;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.ExpiredIteratorException;
import software.amazon.awssdk.services.dynamodb.model.GetRecordsRequest;
import software.amazon.awssdk.services.dynamodb.model.GetRecordsResponse;
import software.amazon.awssdk.services.dynamodb.model.GetShardIteratorRequest;
import software.amazon.awssdk.services.dynamodb.model.GetShardIteratorResponse;
import software.amazon.awssdk.services.dynamodb.model.OperationType;
import software.amazon.awssdk.services.dynamodb.model.Record;
import software.amazon.awssdk.services.dynamodb.model.Shard;
import software.amazon.awssdk.services.dynamodb.model.StreamDescription;
import software.amazon.awssdk.services.dynamodb.model.StreamRecord;
import software.amazon.awssdk.services.dynamodb.model.StreamSpecification;
import software.amazon.awssdk.services.dynamodb.model.StreamViewType;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;

class AuditOutboxStreamsRuntimeTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void lifecycleStartsSubscriberAndStopsWithoutLeavingScheduledWork() {
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AuditOutboxStreamsRuntime runtime = runtime(mock(DynamoDbClient.class),
                mock(DynamoDbStreamsClient.class), mock(AuditOutboxWorker.class), executor);
        AtomicReference<Runnable> scheduled = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class), any(Long.class), any(Long.class),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    scheduled.set(invocation.getArgument(0));
                    return mock(ScheduledFuture.class);
                });

        runtime.start();
        assertTrue(runtime.isRunning());
        assertTrue(scheduled.get() != null);
        runtime.stop();

        assertFalse(runtime.isRunning());
        verify(executor).shutdown();
    }

    @Test
    void readsInsertThroughConsumerAndAdvancesIteratorOnlyAfterSuccessfulHandling() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AuditOutboxStreamsRuntime runtime = runtime(dynamo, streams, worker, executor);
        AtomicReference<Runnable> scheduled = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class), any(Long.class), any(Long.class),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    scheduled.set(invocation.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(
                        tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(
                DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                        .shards(Shard.builder().shardId("shard-1").build()).build()).build());
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("iterator-1").build());
        when(streams.getRecords((GetRecordsRequest) any())).thenReturn(GetRecordsResponse.builder()
                .records(streamRecord()).nextShardIterator("iterator-2").build());
        when(worker.processCandidate(any(AuditOutbox.class), any(Instant.class)))
                .thenReturn(UpdateOutcome.APPLIED);

        runtime.start();
        scheduled.get().run();
        runtime.stop();

        verify(worker).processCandidate(outbox(), NOW);
        verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat((GetRecordsRequest request) ->
                "iterator-1".equals(request.shardIterator())));
    }

    @Test
    void failedConsumerDoesNotAdvanceStreamIteratorAndCanBeRetried() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AtomicLong monotonicNanos = new AtomicLong(TimeUnit.SECONDS.toNanos(31));
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(worker), Clock.fixed(NOW, ZoneOffset.UTC), true, executor,
                monotonicNanos::get);
        AtomicReference<Runnable> scheduled = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class), any(Long.class), any(Long.class),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    scheduled.set(invocation.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(
                        tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(
                DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                        .shards(Shard.builder().shardId("shard-1").build()).build()).build());
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("iterator-1").build());
        when(streams.getRecords((GetRecordsRequest) any())).thenReturn(GetRecordsResponse.builder()
                .records(streamRecord()).nextShardIterator("iterator-2").build());
        org.mockito.Mockito.doThrow(new IllegalStateException("claim read failed"))
                .when(worker).processCandidate(any(AuditOutbox.class), any(Instant.class));

        runtime.start();
        scheduled.get().run();
        monotonicNanos.addAndGet(TimeUnit.SECONDS.toNanos(1));
        scheduled.get().run();
        runtime.stop();

        verify(streams, org.mockito.Mockito.times(2)).getRecords(org.mockito.ArgumentMatchers.argThat((GetRecordsRequest request) ->
                "iterator-1".equals(request.shardIterator())));
    }

    @Test
    void disabledRuntimeDoesNotSubscribe() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(mock(AuditOutboxWorker.class)), Clock.fixed(NOW, ZoneOffset.UTC),
                false, executor);

        runtime.start();

        assertFalse(runtime.isRunning());
        verify(executor, never()).scheduleWithFixedDelay(any(Runnable.class), any(Long.class), any(Long.class),
                any(TimeUnit.class));
    }

    @Test
    void expiredIteratorIsReacquiredFromRetainedHistory() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsRuntime runtime = runtime(dynamo, streams, worker, executor);
        AtomicReference<Runnable> scheduled = schedule(executor);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(streamDescription(
                Shard.builder().shardId("shard-1").build()));
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("initial").build(),
                GetShardIteratorResponse.builder().shardIterator("refreshed").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenThrow(
                ExpiredIteratorException.builder().message("expired").build()).thenReturn(
                        GetRecordsResponse.builder().records(List.of()).nextShardIterator("next").build());

        runtime.start();
        scheduled.get().run();
        scheduled.get().run();
        runtime.stop();

        org.mockito.Mockito.verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat(
                (GetRecordsRequest request) -> "initial".equals(request.shardIterator())));
        org.mockito.Mockito.verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat(
                (GetRecordsRequest request) -> "refreshed".equals(request.shardIterator())));
        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(2)).getShardIterator(
                org.mockito.ArgumentMatchers.argThat((GetShardIteratorRequest request) ->
                        request.shardIteratorType() == software.amazon.awssdk.services.dynamodb.model.ShardIteratorType.TRIM_HORIZON));
    }

    @Test
    void paginatesShardDiscoveryAndWaitsForParentToCloseBeforeStartingChild() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsRuntime runtime = runtime(dynamo, streams, worker, executor);
        AtomicReference<Runnable> scheduled = schedule(executor);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(
                DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                        .shards(Shard.builder().shardId("parent").build()).lastEvaluatedShardId("parent").build()).build(),
                DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                        .shards(Shard.builder().shardId("child").parentShardId("parent").build()).build()).build());
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenAnswer(invocation ->
                GetShardIteratorResponse.builder().shardIterator(invocation.<GetShardIteratorRequest>getArgument(0)
                        .shardId() + "-iterator").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenAnswer(invocation -> {
            String iterator = invocation.<GetRecordsRequest>getArgument(0).shardIterator();
            if ("parent-iterator".equals(iterator)) {
                return GetRecordsResponse.builder().records(streamRecord()).nextShardIterator("parent-drain").build();
            }
            return GetRecordsResponse.builder().records(List.of())
                    .nextShardIterator("parent-drain".equals(iterator) ? null : "child-next").build();
        });
        when(worker.processCandidate(any(AuditOutbox.class), any(Instant.class)))
                .thenReturn(UpdateOutcome.APPLIED);

        runtime.start();
        scheduled.get().run();
        org.mockito.Mockito.verify(streams, never()).getShardIterator(org.mockito.ArgumentMatchers.argThat(
                (GetShardIteratorRequest request) -> "child".equals(request.shardId())));
        scheduled.get().run();
        scheduled.get().run();
        runtime.stop();

        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(2)).describeStream(any(DescribeStreamRequest.class));
        org.mockito.Mockito.verify(streams).describeStream(org.mockito.ArgumentMatchers.argThat(
                (DescribeStreamRequest request) -> "parent".equals(request.exclusiveStartShardId())));
        var order = inOrder(streams, worker);
        order.verify(streams).getShardIterator(org.mockito.ArgumentMatchers.argThat(
                (GetShardIteratorRequest request) -> "parent".equals(request.shardId())));
        order.verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat(
                (GetRecordsRequest request) -> "parent-iterator".equals(request.shardIterator())));
        order.verify(worker).processCandidate(any(AuditOutbox.class), any(Instant.class));
        order.verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat(
                (GetRecordsRequest request) -> "parent-drain".equals(request.shardIterator())));
        order.verify(streams).getShardIterator(org.mockito.ArgumentMatchers.argThat(
                (GetShardIteratorRequest request) -> "child".equals(request.shardId())));
        order.verify(streams).getRecords(org.mockito.ArgumentMatchers.argThat(
                (GetRecordsRequest request) -> "child-iterator".equals(request.shardIterator())));
    }

    @Test
    void runtimeRestartStartsFromStreamHistoryAgainForPollingBackedRecovery() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(streamDescription(
                Shard.builder().shardId("shard-1").build()));
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("restart-iterator").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenReturn(
                GetRecordsResponse.builder().records(List.of()).nextShardIterator("next").build());
        when(worker.processCandidate(any(AuditOutbox.class), any(Instant.class))).thenReturn(UpdateOutcome.APPLIED);

        ScheduledExecutorService firstExecutor = mock(ScheduledExecutorService.class);
        AuditOutboxStreamsRuntime first = runtime(dynamo, streams, worker, firstExecutor);
        AtomicReference<Runnable> firstScheduled = schedule(firstExecutor);
        first.start();
        firstScheduled.get().run();
        first.stop();

        ScheduledExecutorService secondExecutor = mock(ScheduledExecutorService.class);
        AuditOutboxStreamsRuntime restarted = runtime(dynamo, streams, worker, secondExecutor);
        AtomicReference<Runnable> secondScheduled = schedule(secondExecutor);
        restarted.start();
        secondScheduled.get().run();
        restarted.stop();

        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(2)).getShardIterator(
                org.mockito.ArgumentMatchers.argThat((GetShardIteratorRequest request) ->
                        request.shardIteratorType() == software.amazon.awssdk.services.dynamodb.model.ShardIteratorType.TRIM_HORIZON));
    }

    @Test
    void replaysWholeBatchWhenSecondRecordFailsSoLaterRecordsAreNotSkipped() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AtomicLong monotonicNanos = new AtomicLong(TimeUnit.SECONDS.toNanos(31));
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(worker), Clock.fixed(NOW, ZoneOffset.UTC), true, executor,
                monotonicNanos::get);
        AtomicReference<Runnable> scheduled = schedule(executor);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(streamDescription(
                Shard.builder().shardId("shard-1").build()));
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("iterator-1").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenReturn(GetRecordsResponse.builder()
                .records(List.of(streamRecord().get(0), streamRecord().get(0)))
                .nextShardIterator("iterator-2").build());
        AtomicInteger deliveries = new AtomicInteger();
        when(worker.processCandidate(any(AuditOutbox.class), any(Instant.class))).thenAnswer(invocation -> {
            if (deliveries.incrementAndGet() == 2) throw new IllegalStateException("second record failed");
            return UpdateOutcome.APPLIED;
        });

        runtime.start();
        scheduled.get().run();
        monotonicNanos.addAndGet(TimeUnit.SECONDS.toNanos(1));
        scheduled.get().run();
        runtime.stop();

        assertTrue(deliveries.get() == 4);
        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(2)).getRecords(
                org.mockito.ArgumentMatchers.argThat((GetRecordsRequest request) ->
                        "iterator-1".equals(request.shardIterator())));
    }

    @Test
    void discoversNewShardOnSubsequentRefresh() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AtomicLong monotonicNanos = new AtomicLong(TimeUnit.SECONDS.toNanos(31));
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(mock(AuditOutboxWorker.class)), Clock.fixed(NOW, ZoneOffset.UTC), true,
                executor, monotonicNanos::get);
        AtomicReference<Runnable> scheduled = schedule(executor);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(
                streamDescription(Shard.builder().shardId("shard-1").build()),
                streamDescription(Shard.builder().shardId("shard-1").build(),
                        Shard.builder().shardId("shard-2").build()));
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenAnswer(invocation ->
                GetShardIteratorResponse.builder().shardIterator(invocation.<GetShardIteratorRequest>getArgument(0)
                        .shardId() + "-iterator").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenReturn(
                GetRecordsResponse.builder().records(List.of()).nextShardIterator("next").build());

        runtime.start();
        scheduled.get().run();
        monotonicNanos.addAndGet(TimeUnit.SECONDS.toNanos(31));
        scheduled.get().run();
        runtime.stop();

        org.mockito.Mockito.verify(streams).getShardIterator(org.mockito.ArgumentMatchers.argThat(
                (GetShardIteratorRequest request) -> "shard-2".equals(request.shardId())));
    }

    @Test
    void transientAwsReadFailureIsRetriedAfterBackoffWithoutAdvancingIterator() {
        DynamoDbClient dynamo = mock(DynamoDbClient.class);
        DynamoDbStreamsClient streams = mock(DynamoDbStreamsClient.class);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        AtomicLong monotonicNanos = new AtomicLong(TimeUnit.SECONDS.toNanos(31));
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(mock(AuditOutboxWorker.class)), Clock.fixed(NOW, ZoneOffset.UTC), true,
                executor, monotonicNanos::get);
        AtomicReference<Runnable> scheduled = schedule(executor);
        when(dynamo.describeTable(any(software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest.class)))
                .thenReturn(DescribeTableResponse.builder().table(tableDescription()).build());
        when(streams.describeStream(any(DescribeStreamRequest.class))).thenReturn(streamDescription(
                Shard.builder().shardId("shard-1").build()));
        when(streams.getShardIterator(any(GetShardIteratorRequest.class))).thenReturn(
                GetShardIteratorResponse.builder().shardIterator("stable-iterator").build());
        when(streams.getRecords(any(GetRecordsRequest.class))).thenThrow(
                software.amazon.awssdk.services.dynamodb.model.DynamoDbException.builder()
                        .message("temporary service failure").build()).thenReturn(
                                GetRecordsResponse.builder().records(List.of()).nextShardIterator("next").build());

        runtime.start();
        scheduled.get().run();
        monotonicNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(500));
        scheduled.get().run();
        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(1)).getRecords(any(GetRecordsRequest.class));
        monotonicNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(500));
        scheduled.get().run();
        runtime.stop();

        org.mockito.Mockito.verify(streams, org.mockito.Mockito.times(2)).getRecords(
                org.mockito.ArgumentMatchers.argThat((GetRecordsRequest request) ->
                        "stable-iterator".equals(request.shardIterator())));
    }

    private static AtomicReference<Runnable> schedule(ScheduledExecutorService executor) {
        AtomicReference<Runnable> scheduled = new AtomicReference<>();
        when(executor.scheduleWithFixedDelay(any(Runnable.class), any(Long.class), any(Long.class),
                any(TimeUnit.class))).thenAnswer(invocation -> {
                    scheduled.set(invocation.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        return scheduled;
    }

    private static DescribeStreamResponse streamDescription(Shard shard) {
        return DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                .shards(shard).build()).build();
    }

    private static DescribeStreamResponse streamDescription(Shard first, Shard second) {
        return DescribeStreamResponse.builder().streamDescription(StreamDescription.builder()
                .shards(first, second).build()).build();
    }

    private static AuditOutboxStreamsRuntime runtime(DynamoDbClient dynamo, DynamoDbStreamsClient streams,
            AuditOutboxWorker worker, ScheduledExecutorService executor) {
        return new AuditOutboxStreamsRuntime(dynamo, streams, "coordination",
                new AuditOutboxStreamsConsumer(worker), Clock.fixed(NOW, ZoneOffset.UTC), true, executor);
    }

    private static List<Record> streamRecord() {
        return List.of(Record.builder().eventName(OperationType.INSERT)
                .dynamodb(StreamRecord.builder().newImage(DynamoDbAuditMapper.outboxItem(outbox())).build()).build());
    }

    private static TableDescription tableDescription() {
        return TableDescription.builder().latestStreamArn("stream-arn")
                .streamSpecification(StreamSpecification.builder().streamEnabled(true)
                        .streamViewType(StreamViewType.NEW_IMAGE).build()).build();
    }

    private static AuditOutbox outbox() {
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("stream-event", "stream-user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "operation", null, "correlation",
                NOW, 1, AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
        return new AuditOutbox("stream-event", "stream-user", 1, "OPERATION_CREATED", "INFO", NOW, 1,
                event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW,
                new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event), "DELIVERY");
    }
}
