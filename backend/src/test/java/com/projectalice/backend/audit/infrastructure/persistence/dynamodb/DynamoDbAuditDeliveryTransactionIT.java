package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.SystemAuditEventHashV1;
import com.projectalice.backend.audit.application.AuditOutboxWorker;
import com.projectalice.backend.audit.infrastructure.AuditOutboxStreamsConsumer;
import com.projectalice.backend.audit.infrastructure.AuditOutboxStreamsRuntime;
import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.net.URI;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.StreamSpecification;
import software.amazon.awssdk.services.dynamodb.model.StreamViewType;

class DynamoDbAuditDeliveryTransactionIT {
    private static final GenericContainer<?> DYNAMODB = new GenericContainer<>("amazon/dynamodb-local:3.3.0")
            .withExposedPorts(8000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static DynamoDbClient client;
    private static DynamoDbStreamsClient streamsClient;
    private static DynamoDbAuditRepository repository;
    private static AuditTableNames tables;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        streamsClient = DynamoDbStreamsClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        tables = new AuditTableNames("audit-events-" + UUID.randomUUID(), "audit-coordination-" + UUID.randomUUID());
        createTable(tables.eventTableName());
        createTable(tables.coordinationTableName(), true);
        repository = new DynamoDbAuditRepository(client, tables);
    }

    @AfterAll
    static void stop() {
        if (streamsClient != null) streamsClient.close();
        if (client != null) client.close();
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test
    void firstDeliveryAtomicallyCreatesEventAndCursorAndCompletesOutbox() {
        Fixture f = claimed(1);
        execute(actions(f, Optional.empty(), NOW));
        assertEquals(DynamoDbAuditMapper.eventItem(f.outbox().eventSnapshot().event()), event(f));
        var saved = rawOutbox(f);
        assertEquals("COMPLETED", saved.get("status").s());
        assertEquals(NOW.toString(), saved.get("updatedAt").s());
        assertEquals(Long.toString(NOW.plusSeconds(7 * 86400).getEpochSecond()), saved.get("expiresAtEpochSeconds").n());
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(f.outbox().userId(), 1, 1)), cursor(f));
    }

    @Test
    void systemScopeSecurityOutboxSharesTransactionAndUsesDedicatedSequenceAndThreeActionDelivery() {
        clearTables();
        var factory = new DynamoDbAuditActionFactory(client, tables);
        var securityStatePut = software.amazon.awssdk.services.dynamodb.model.Put.builder()
                .tableName(tables.coordinationTableName())
                .item(Map.of("pk", DynamoDbAuditKeys.s("TEST_SECURITY_STATE"), "sk", DynamoDbAuditKeys.s("ONE"),
                        "value", DynamoDbAuditKeys.s("committed")))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build();
        var transaction = factory.securityTransaction(AuditScope.SYSTEM, null,
                "SECURITY_AUTHENTICATION_REJECTED",
                "{\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\",\"occurredAt\":\"2026-11-29T12:00:00.000000000Z\"}",
                NOW, List.of(TransactWriteItem.builder().put(securityStatePut).build()));
        assertEquals(4, transaction.actions().size());
        client.transactWriteItems(r -> r.transactItems(transaction.actions()));

        assertEquals(1L, repository.findSystemSequence().orElseThrow().lastSequence());
        assertEquals("committed", client.getItem(r -> r.tableName(tables.coordinationTableName())
                .key(Map.of("pk", DynamoDbAuditKeys.s("TEST_SECURITY_STATE"), "sk", DynamoDbAuditKeys.s("ONE")))
                .consistentRead(true)).item().get("value").s());
        AuditOutbox outbox = repository.findSystemOutbox(1, transaction.event().eventId()).orElseThrow();
        assertNull(outbox.userId());
        assertEquals(AuditScope.SYSTEM, outbox.scope());
        assertEquals(SystemAuditEventHashV1.VERSION, outbox.hashVersion());
        assertEquals(SystemAuditEventHashV1.Verification.VALID, SystemAuditEventHashV1.verify(outbox.eventSnapshot().event()));

        UUID workerId = UUID.randomUUID();
        try (var worker = new AuditOutboxWorker(repository, tables, workerId, false)) {
            assertEquals(1, worker.processAllShards(workerId.toString(), NOW.toEpochMilli()));
        }
        assertEquals(transaction.event(), repository.findSystemEvent(NOW, transaction.event().eventId()).orElseThrow());
        assertEquals(1L, repository.findSystemCursor().orElseThrow().lastDeliveredSequence());
        assertEquals(AuditOutboxStatus.COMPLETED,
                repository.findSystemOutbox(1, transaction.event().eventId()).orElseThrow().status());
    }

    @Test
    void simultaneousStreamsAndPollingDeliveryProduceOneEventAndOneCursorAdvance() throws Exception {
        clearTables();
        AuditOutbox pending = pendingOutbox();
        client.putItem(r -> r.tableName(tables.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(pending)));
        UUID workerId = UUID.randomUUID();
        try (var worker = new AuditOutboxWorker(repository, tables, workerId, false);
                var callers = Executors.newFixedThreadPool(2)) {
            var consumer = new AuditOutboxStreamsConsumer(worker);
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var streams = callers.submit(() -> {
                ready.countDown();
                start.await();
                return consumer.processRecord("INSERT", DynamoDbAuditMapper.outboxItem(pending), NOW).orElseThrow();
            });
            var polling = callers.submit(() -> {
                ready.countDown();
                start.await();
                return worker.processAllShards(workerId.toString(), NOW.toEpochMilli());
            });
            ready.await();
            start.countDown();
            UpdateOutcome streamsOutcome = streams.get();
            int pollingDeliveries = polling.get();

            assertTrue(streamsOutcome == UpdateOutcome.APPLIED || streamsOutcome == UpdateOutcome.NOT_ELIGIBLE);
            assertEquals(1, (streamsOutcome == UpdateOutcome.APPLIED ? 1 : 0) + pollingDeliveries);
            assertDeliveredExactlyOnce(pending);
        }
    }

    @Test
    void eitherSourceCanWinBeforeTheOtherWithoutAllowingASecondDelivery() {
        for (boolean streamsFirst : List.of(true, false)) {
            clearTables();
            AuditOutbox pending = pendingOutbox();
            client.putItem(r -> r.tableName(tables.coordinationTableName())
                    .item(DynamoDbAuditMapper.outboxItem(pending)));
            UUID workerId = UUID.randomUUID();
            try (var worker = new AuditOutboxWorker(repository, tables, workerId, false)) {
                var consumer = new AuditOutboxStreamsConsumer(worker);
                if (streamsFirst) {
                    assertEquals(UpdateOutcome.APPLIED, consumer.processRecord("INSERT",
                            DynamoDbAuditMapper.outboxItem(pending), NOW).orElseThrow());
                    assertEquals(0, worker.processAllShards(workerId.toString(), NOW.toEpochMilli()));
                } else {
                    assertEquals(1, worker.processAllShards(workerId.toString(), NOW.toEpochMilli()));
                    assertEquals(UpdateOutcome.NOT_ELIGIBLE, consumer.processRecord("INSERT",
                            DynamoDbAuditMapper.outboxItem(pending), NOW).orElseThrow());
                }
            }
            assertDeliveredExactlyOnce(pending);
        }
    }

    @Test
    void localStreamsInsertDrivesWorkerAndThreeActionDelivery() throws Exception {
        clearTables();
        var tableDescription = client.describeTable(r -> r.tableName(tables.coordinationTableName())).table();
        assertEquals(StreamViewType.NEW_IMAGE, tableDescription.streamSpecification().streamViewType());
        assertTrue(tableDescription.latestStreamArn() != null && !tableDescription.latestStreamArn().isBlank());
        String unrelatedId = UUID.randomUUID().toString();
        Map<String, AttributeValue> unrelatedKey = Map.of("pk", DynamoDbAuditKeys.s("UNRELATED#" + unrelatedId),
                "sk", DynamoDbAuditKeys.s("ITEM"));
        client.putItem(r -> r.tableName(tables.coordinationTableName()).item(Map.of(
                "pk", unrelatedKey.get("pk"), "sk", unrelatedKey.get("sk"),
                "itemType", DynamoDbAuditKeys.s("NOT_AUDIT_OUTBOX"))));
        client.updateItem(r -> r.tableName(tables.coordinationTableName()).key(unrelatedKey)
                .updateExpression("SET #value = :value")
                .expressionAttributeNames(Map.of("#value", "value"))
                .expressionAttributeValues(Map.of(":value", DynamoDbAuditKeys.s("modified"))));
        client.deleteItem(r -> r.tableName(tables.coordinationTableName()).key(unrelatedKey));

        AuditOutbox pending = pendingOutbox();
        AuditOutboxWorker worker = new AuditOutboxWorker(repository, tables, UUID.randomUUID(), false);
        AuditOutboxStreamsRuntime runtime = new AuditOutboxStreamsRuntime(client, streamsClient,
                tables.coordinationTableName(), new AuditOutboxStreamsConsumer(worker),
                Clock.fixed(NOW, ZoneOffset.UTC), true);
        try {
            runtime.start();
            client.putItem(r -> r.tableName(tables.coordinationTableName())
                    .item(DynamoDbAuditMapper.outboxItem(pending)));
            await(() -> "COMPLETED".equals(rawOutbox(pending).get("status").s()));

            assertDeliveredExactlyOnce(pending);
            var allEvents = client.scan(r -> r.tableName(tables.eventTableName()).consistentRead(true));
            assertEquals(1, allEvents.items().size());
            assertEquals(pending.eventId(), allEvents.items().get(0).get("eventId").s());
        } finally {
            runtime.stop();
            worker.close();
        }
    }

    @Test
    void pollingStillDeliversWhenLocalStreamsRuntimeIsDisabled() {
        clearTables();
        AuditOutbox pending = pendingOutbox();
        client.putItem(r -> r.tableName(tables.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(pending)));
        UUID workerId = UUID.randomUUID();
        try (var worker = new AuditOutboxWorker(repository, tables, workerId, false)) {
            var disabledRuntime = new AuditOutboxStreamsRuntime(client, streamsClient,
                    tables.coordinationTableName(), new AuditOutboxStreamsConsumer(worker),
                    Clock.fixed(NOW, ZoneOffset.UTC), false);
            disabledRuntime.start();
            assertEquals(1, worker.processAllShards(workerId.toString(), NOW.toEpochMilli()));
            assertDeliveredExactlyOnce(pending);
            disabledRuntime.stop();
        }
    }

    @Test
    void existingPreviousCursorAdvancesOnlyItsOwnSequenceAndVersion() {
        Fixture f = claimed(2);
        AuditDeliveryCursor previous = new AuditDeliveryCursor(f.outbox().userId(), 1, 7);
        putCursor(previous);
        execute(actions(f, Optional.of(previous), NOW));
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(f.outbox().userId(), 2, 8)), cursor(f));
        assertEquals("COMPLETED", rawOutbox(f).get("status").s());
        assertFalse(event(f).isEmpty());
    }

    @Test
    void missingLaterCursorNeverProducesActionsOrChangesStoredItems() {
        Fixture f = claimed(2);
        var before = rawOutbox(f);
        assertThrows(IllegalArgumentException.class, () -> actions(f, Optional.empty(), NOW));
        assertEquals(before, rawOutbox(f));
        assertTrue(event(f).isEmpty());
        assertTrue(cursor(f).isEmpty());
    }

    @Test
    void reconciliationPurposeRejectsEvenAClaimForgedFromTheNewOwnerAndEpoch() {
        Fixture f = claimed(1);
        var reclaim = repository.reclaimExpiredForReconciliation(f.outbox(), UUID.randomUUID(), NOW.plusSeconds(60));
        assertEquals(UpdateOutcome.APPLIED, reclaim.outcome());
        var r = reclaim.value();
        Claim forged = new Claim(r.ref(), r.ownerId(), r.epoch(), r.leaseExpiresAt());
        AuditOutbox observed = read(f);
        var before = rawOutbox(f);
        var stagedOnly = DynamoDbAuditDeliveryTransaction.buildVerified(tables, observed, forged, Optional.empty(), NOW.plusSeconds(61));
        assertThrows(TransactionCanceledException.class, () -> execute(stagedOnly));
        assertEquals(before, rawOutbox(f));
        assertEquals("RECONCILIATION", before.get("claimPurpose").s());
        assertTrue(event(f).isEmpty());
        assertTrue(cursor(f).isEmpty());
    }

    @Test
    void reclaimedEpochAndOldWorkerFenceTheWholeTransaction() {
        Fixture f = claimed(1);
        var staleActions = actions(f, Optional.empty(), NOW);
        var reclaim = repository.reclaimExpiredForReconciliation(f.outbox(), UUID.randomUUID(), NOW.plusSeconds(60));
        assertEquals(UpdateOutcome.APPLIED, reclaim.outcome());
        var before = rawOutbox(f);
        assertThrows(TransactionCanceledException.class, () -> execute(staleActions));
        assertEquals(before, rawOutbox(f));
        assertTrue(event(f).isEmpty());
        assertTrue(cursor(f).isEmpty());
    }

    @Test
    void workerFencesExpiredLeaseReadsAllThreeItemsAndRedeliversOnlyAfterAbsentEventAndPreviousCursor() {
        Fixture f = claimed(1);
        updateOutbox(f, "SET leaseExpiresAtEpochMillis = :value", DynamoDbAuditKeys.n(NOW.toEpochMilli()));
        AuditOutbox expired = read(f);
        UUID newWorker = UUID.randomUUID();
        var worker = new AuditOutboxWorker(repository, tables, newWorker, false);

        assertEquals(UpdateOutcome.APPLIED, worker.processCandidate(expired, NOW.plusSeconds(60)));

        assertFalse(event(f).isEmpty());
        assertEquals("COMPLETED", rawOutbox(f).get("status").s());
        assertEquals("DELIVERY", rawOutbox(f).get("claimPurpose").s());
        assertEquals(2L, Long.parseLong(rawOutbox(f).get("claimEpoch").n()));
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(f.outbox().userId(), 1, 1)), cursor(f));
        assertEquals(0L, Long.parseLong(rawOutbox(f).get("attemptCount").n()));
    }

    @Test
    void missingLaterCursorWaitsWhenPredecessorIsNotCompleted() {
        Fixture f = claimed(2);
        AuditEvent priorEvent = AuditEventHashV1.withHash(new AuditEvent(UUID.randomUUID().toString(),
                f.outbox().userId(), 1, "OPERATION_CREATED", "INFO", null, null, null, null,
                "prior-operation", null, "prior-correlation", NOW.minusSeconds(10), 1,
                AuditEventHashV1.payloadV1("prior-operation", "prior-correlation"), null, null));
        AuditOutbox prior = new AuditOutbox(priorEvent.eventId(), priorEvent.userId(), 1,
                priorEvent.eventType(), priorEvent.severity(), priorEvent.timestamp(), priorEvent.schemaVersion(),
                priorEvent.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW,
                new AuditEventSnapshot(1, priorEvent), "DELIVERY");
        client.putItem(r -> r.tableName(tables.coordinationTableName()).item(DynamoDbAuditMapper.outboxItem(prior)));
        updateOutbox(f, "SET leaseExpiresAtEpochMillis = :value", DynamoDbAuditKeys.n(NOW.toEpochMilli()));
        var worker = new AuditOutboxWorker(repository, tables, UUID.randomUUID(), false);

        assertEquals(UpdateOutcome.NOT_ELIGIBLE, worker.processCandidate(read(f), NOW.plusSeconds(60)));

        assertTrue(event(f).isEmpty());
        assertTrue(cursor(f).isEmpty());
        assertEquals("PROCESSING", rawOutbox(f).get("status").s());
        assertEquals("RECONCILIATION", rawOutbox(f).get("claimPurpose").s());
        assertEquals(0L, Long.parseLong(rawOutbox(f).get("attemptCount").n()));
    }

    @Test
    void epochAloneFencesOldActionEvenIfOwnerAndPurposeRemainTheSame() {
        Fixture f = claimed(1);
        var staleActions = actions(f, Optional.empty(), NOW);
        updateOutbox(f, "SET claimEpoch = :value", DynamoDbAuditKeys.n(f.claim().epoch() + 1));
        assertRollback(f, staleActions);
    }

    @Test
    void changedSnapshotAndKnownOutboxFieldsAfterObservationRejectDelivery() {
        Fixture f = claimed(1);
        var staleActions = actions(f, Optional.empty(), NOW);
        Map<String, AttributeValue> altered = new HashMap<>(rawOutbox(f).get("eventSnapshot").m());
        altered.put("actorId", DynamoDbAuditKeys.s("changed"));
        updateOutbox(f, "SET eventSnapshot = :value", AttributeValue.builder().m(altered).build());
        assertRollback(f, staleActions);

        Fixture g = claimed(1);
        var staleFields = actions(g, Optional.empty(), NOW);
        updateOutbox(g, "SET payload = :value", DynamoDbAuditKeys.s("changed"));
        assertRollback(g, staleFields);

        Fixture h = claimed(1);
        var staleMap = actions(h, Optional.empty(), NOW);
        Map<String, AttributeValue> expanded = new HashMap<>(rawOutbox(h).get("eventSnapshot").m());
        expanded.put("unexpected", DynamoDbAuditKeys.s("new"));
        updateOutbox(h, "SET eventSnapshot = :value", AttributeValue.builder().m(expanded).build());
        assertRollback(h, staleMap);
    }

    @Test
    void expiredLeaseMissingOutboxAndChangedIdentityAllRejectAndRollback() {
        Fixture f = claimed(1);
        var expiredActions = actions(f, Optional.empty(), NOW);
        updateOutbox(f, "SET leaseExpiresAtEpochMillis = :value", DynamoDbAuditKeys.n(NOW.toEpochMilli()));
        assertRollback(f, expiredActions);

        Fixture g = claimed(1);
        var missingActions = actions(g, Optional.empty(), NOW);
        client.deleteItem(r -> r.tableName(tables.coordinationTableName()).key(outboxKey(g)));
        assertRollback(g, missingActions);

        Fixture h = claimed(1);
        var identityActions = actions(h, Optional.empty(), NOW);
        updateOutbox(h, "SET userId = :value", DynamoDbAuditKeys.s("different"));
        assertRollback(h, identityActions);
    }

    @Test
    void concurrentCursorCreationOrVersionChangeRollsBackEventAndOutbox() {
        Fixture f = claimed(1);
        var staleActions = actions(f, Optional.empty(), NOW);
        putCursor(new AuditDeliveryCursor(f.outbox().userId(), 1, 1));
        var before = rawOutbox(f);
        var existingCursor = cursor(f);
        assertThrows(TransactionCanceledException.class, () -> execute(staleActions));
        assertTrue(event(f).isEmpty());
        assertEquals(before, rawOutbox(f));
        assertEquals(existingCursor, cursor(f));

        Fixture g = claimed(2);
        AuditDeliveryCursor previous = new AuditDeliveryCursor(g.outbox().userId(), 1, 2);
        putCursor(previous);
        var staleVersion = actions(g, Optional.of(previous), NOW);
        putCursor(new AuditDeliveryCursor(g.outbox().userId(), 1, 3));
        var priorOutbox = rawOutbox(g);
        var priorCursor = cursor(g);
        assertThrows(TransactionCanceledException.class, () -> execute(staleVersion));
        assertTrue(event(g).isEmpty());
        assertEquals(priorOutbox, rawOutbox(g));
        assertEquals(priorCursor, cursor(g));
    }

    @Test
    void existingEventIsNeverOverwrittenOrRepairedWithTwoActions() {
        Fixture f = claimed(1);
        var existing = new HashMap<>(DynamoDbAuditMapper.eventItem(f.outbox().eventSnapshot().event()));
        existing.put("actorId", DynamoDbAuditKeys.s("original"));
        client.putItem(r -> r.tableName(tables.eventTableName()).item(existing));
        var before = rawOutbox(f);
        assertThrows(TransactionCanceledException.class, () -> execute(actions(f, Optional.empty(), NOW)));
        assertEquals(existing, event(f));
        assertEquals(before, rawOutbox(f));
        assertTrue(cursor(f).isEmpty());
    }

    private record Fixture(AuditOutbox outbox, Claim claim) {}

    private static AuditOutbox pendingOutbox() {
        String user = "user-" + UUID.randomUUID();
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent(UUID.randomUUID().toString(), user,
                1, "OPERATION_CREATED", "INFO", "SYSTEM", "actor", "OPERATION", "target",
                "operation", null, "correlation", NOW, 1,
                AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
        return new AuditOutbox(event.eventId(), user, 1, event.eventType(), event.severity(), NOW,
                1, event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW,
                new AuditEventSnapshot(1, event), "DELIVERY");
    }

    private static void assertDeliveredExactlyOnce(AuditOutbox outbox) {
        var event = client.getItem(r -> r.tableName(tables.eventTableName()).key(DynamoDbAuditKeys.eventKey(
                outbox.userId(), outbox.timestamp(), outbox.eventId())).consistentRead(true)).item();
        assertEquals(DynamoDbAuditMapper.eventItem(outbox.eventSnapshot().event()), event);
        var storedOutbox = client.getItem(r -> r.tableName(tables.coordinationTableName()).key(
                DynamoDbAuditKeys.outboxKey(outbox.userId(), outbox.sequence(), outbox.eventId()))
                .consistentRead(true)).item();
        assertEquals("COMPLETED", storedOutbox.get("status").s());
        var cursor = client.getItem(r -> r.tableName(tables.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(outbox.userId())).consistentRead(true)).item();
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(outbox.userId(), 1, 1)), cursor);
    }

    private static void clearTables() {
        for (String table : List.of(tables.coordinationTableName(), tables.eventTableName())) {
            Map<String, AttributeValue> startKey = null;
            do {
                Map<String, AttributeValue> pageStartKey = startKey;
                var page = client.scan(r -> {
                    r.tableName(table);
                    if (pageStartKey != null) r.exclusiveStartKey(pageStartKey);
                });
                for (Map<String, AttributeValue> item : page.items()) {
                    client.deleteItem(r -> r.tableName(table).key(Map.of(
                            "pk", item.get("pk"), "sk", item.get("sk"))));
                }
                startKey = page.lastEvaluatedKey();
            } while (startKey != null && !startKey.isEmpty());
        }
    }

    private static Fixture claimed(long sequence) {
        String user = "user-" + UUID.randomUUID();
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent(UUID.randomUUID().toString(), user,
                sequence, "OPERATION_CREATED", "INFO", "SYSTEM", "actor", "OPERATION", "target",
                "operation", null, "correlation", NOW, 1,
                AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
        AuditOutbox pending = new AuditOutbox(event.eventId(), user, sequence, event.eventType(), event.severity(), NOW,
                1, event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW,
                new AuditEventSnapshot(1, event), "DELIVERY");
        client.putItem(r -> r.tableName(tables.coordinationTableName()).item(DynamoDbAuditMapper.outboxItem(pending)));
        var result = repository.claimInitial(pending, UUID.randomUUID(), NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        return new Fixture(repository.findOutbox(user, sequence, event.eventId()).orElseThrow(), result.value());
    }

    private static List<TransactWriteItem> actions(Fixture f, Optional<AuditDeliveryCursor> observed, Instant now) {
        return DynamoDbAuditDeliveryTransaction.buildVerified(tables, f.outbox(), f.claim(), observed, now);
    }

    // Executing staged, unverified actions is confined to this integration test.
    private static void execute(List<TransactWriteItem> actions) {
        client.transactWriteItems(r -> r.transactItems(actions));
    }

    private static void assertRollback(Fixture f, List<TransactWriteItem> actions) {
        var before = rawOutbox(f);
        assertThrows(TransactionCanceledException.class, () -> execute(actions));
        assertEquals(before, rawOutbox(f));
        assertTrue(event(f).isEmpty());
        assertTrue(cursor(f).isEmpty());
    }

    private static void updateOutbox(Fixture f, String expression, AttributeValue value) {
        client.updateItem(r -> r.tableName(tables.coordinationTableName()).key(outboxKey(f))
                .updateExpression(expression).expressionAttributeValues(Map.of(":value", value)));
    }

    private static AuditOutbox read(Fixture f) {
        return repository.findOutbox(f.outbox().userId(), f.outbox().sequence(), f.outbox().eventId()).orElseThrow();
    }

    private static Map<String, AttributeValue> outboxKey(Fixture f) {
        return DynamoDbAuditKeys.outboxKey(f.outbox().userId(), f.outbox().sequence(), f.outbox().eventId());
    }

    private static Map<String, AttributeValue> rawOutbox(Fixture f) {
        return rawOutbox(f.outbox());
    }

    private static Map<String, AttributeValue> rawOutbox(AuditOutbox outbox) {
        return client.getItem(r -> r.tableName(tables.coordinationTableName()).key(DynamoDbAuditKeys.outboxKey(
                outbox.userId(), outbox.sequence(), outbox.eventId())).consistentRead(true)).item();
    }

    private static Map<String, AttributeValue> event(Fixture f) {
        return client.getItem(r -> r.tableName(tables.eventTableName()).key(DynamoDbAuditKeys.eventKey(
                f.outbox().userId(), f.outbox().timestamp(), f.outbox().eventId())).consistentRead(true)).item();
    }

    private static Map<String, AttributeValue> cursor(Fixture f) {
        return client.getItem(r -> r.tableName(tables.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(f.outbox().userId())).consistentRead(true)).item();
    }

    private static void putCursor(AuditDeliveryCursor cursor) {
        client.putItem(r -> r.tableName(tables.coordinationTableName()).item(DynamoDbAuditMapper.cursorItem(cursor)));
    }

    private static void createTable(String table) {
        createTable(table, false);
    }

    private static void createTable(String table, boolean streamsEnabled) {
        var request = software.amazon.awssdk.services.dynamodb.model.CreateTableRequest.builder().tableName(table)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build());
        if (streamsEnabled) request.streamSpecification(StreamSpecification.builder()
                .streamEnabled(true).streamViewType(StreamViewType.NEW_IMAGE).build());
        client.createTable(request.build());
        client.waiter().waitUntilTableExists(r -> r.tableName(table));
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("Timed out waiting for DynamoDB Local Streams delivery");
    }
}
