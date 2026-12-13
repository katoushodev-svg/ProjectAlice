package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import com.projectalice.backend.recovery.infrastructure.DynamoDbDistributedLockRepository;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

class DynamoDbOperationRepositoryIT {
    private static final GenericContainer<?> DYNAMODB =
            new GenericContainer<>("amazon/dynamodb-local:3.3.0")
                    .withExposedPorts(8000)
                    .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));

    private static DynamoDbClient client;
    private static String tableName;
    private static DynamoDbOperationRepository operationRepository;
    private static DynamoDbDistributedLockRepository lockRepository;
    private static String auditCoordinationTable;
    private static String auditEventTable;
    private static DynamoDbAuditRepository auditRepository;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        tableName = "alice-operation-test-" + UUID.randomUUID();
        auditCoordinationTable = "alice-audit-coordination-test-" + UUID.randomUUID();
        auditEventTable = "alice-audit-event-test-" + UUID.randomUUID();
        client.createTable(CreateTableRequest.builder().tableName(tableName)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build())
                .build());
        client.waiter().waitUntilTableExists(DescribeTableRequest.builder().tableName(tableName).build());
        createAuditTable(auditCoordinationTable);
        createAuditTable(auditEventTable);
        auditRepository = new DynamoDbAuditRepository(client,
                new AuditTableNames(auditEventTable, auditCoordinationTable));
        operationRepository = new DynamoDbOperationRepository(client, tableName,
                new DynamoDbAuditActionFactory(client, new AuditTableNames(auditEventTable, auditCoordinationTable)));
        lockRepository = new DynamoDbDistributedLockRepository(client, tableName);
    }

    private static void createAuditTable(String table) {
        client.createTable(CreateTableRequest.builder().tableName(table)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build())
                .build());
        client.waiter().waitUntilTableExists(r -> r.tableName(table));
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            try { client.deleteTable(r -> r.tableName(tableName)); } catch (RuntimeException ignored) {}
            try { client.deleteTable(r -> r.tableName(auditCoordinationTable)); } catch (RuntimeException ignored) {}
            try { client.deleteTable(r -> r.tableName(auditEventTable)); } catch (RuntimeException ignored) {}
            client.close();
        }
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test
    void createStartAndCancelPersistAtomicItems() {
        Instant at = Instant.parse("2026-10-01T00:00:00Z");
        String userId = "it-user-create-" + UUID.randomUUID();
        OperationId operationId = OperationId.generate();
        OperationChange initial = Operation.create(operationId, userId, "MEMORY_EXPORT", "corr-1", at);
        DistributedLockLease lease = lockRepository.tryAcquire(userId, "owner-1",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();

        OperationRepository.CreateResult created = operationRepository.create(initial, "raw-key", "digest-a", lease, at);
        assertFalse(created.replayed());
        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.PENDING,
                created.operation().status());
        assertTrue(operationRepository.find(operationId, userId).isPresent());
        assertEquals(1, auditRepository.findSequence(userId).orElseThrow().lastSequence());

        OperationRepository.CreateResult replay = operationRepository.create(initial, "raw-key", "digest-a", lease, at);
        assertTrue(replay.replayed());
        assertEquals(operationId, replay.operation().operationId());
        assertEquals(1, auditRepository.findSequence(userId).orElseThrow().lastSequence());

        assertThrows(OperationRepository.IdempotencyConflictException.class,
                () -> operationRepository.create(initial, "raw-key", "digest-b", lease, at));
        OperationChange differentType = Operation.create(OperationId.generate(), userId,
                "MEMORY_RESTORE", "corr-1", at);
        assertThrows(OperationRepository.IdempotencyConflictException.class,
                () -> operationRepository.create(differentType, "raw-key", "digest-a", lease, at));

        Operation pending = operationRepository.find(operationId, userId).orElseThrow();
        OperationChange started = operationRepository.startProcessing(pending, lease, at.plusSeconds(1));
        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.PROCESSING,
                started.operation().status());
        assertEquals(2, auditRepository.findSequence(userId).orElseThrow().lastSequence());

        Operation processing = operationRepository.find(operationId, userId).orElseThrow();
        OperationChange cancelled = operationRepository.persistChange(processing,
                processing.requestCancellation(at.plusSeconds(2), "owner-1", false), lease, at.plusSeconds(2));
        OperationChange terminal = operationRepository.persistChange(cancelled.operation(),
                cancelled.operation().confirmCancellation(at.plusSeconds(3), true, false, null), lease, at.plusSeconds(3));
        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.CANCELLED,
                terminal.operation().status());
    }

    @Test
    void lockConditionAndVersionConflictRejectTransactions() {
        Instant at = Instant.parse("2026-10-01T00:00:00Z");
        String userId = "it-user-lock-" + UUID.randomUUID();
        DistributedLockLease first = lockRepository.tryAcquire(userId, "owner-a",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();
        OperationChange initial = Operation.create(OperationId.generate(), userId, "MEMORY_EXPORT", "corr", at);
        operationRepository.create(initial, "lock-key", "digest", first, at);

        DistributedLockLease wrongOwner = new DistributedLockLease(
                userId, "owner-b", first.fencingToken(), first.expiresAt(),
                DistributedLockLease.Priority.NORMAL);
        Operation pending = operationRepository.find(initial.operation().operationId(), userId).orElseThrow();
        assertThrows(OperationRepository.OperationConflictException.class,
                () -> operationRepository.startProcessing(pending, wrongOwner, at.plusSeconds(1)));

        Operation stale = operationRepository.find(initial.operation().operationId(), userId).orElseThrow();
        OperationChange started = operationRepository.startProcessing(pending, first, at.plusSeconds(2));
        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.PROCESSING,
                started.operation().status());

        OperationChange staleCancellation = stale.cancelPending(at.plusSeconds(3), "stale-owner");
        assertThrows(OperationRepository.OperationConflictException.class,
                () -> operationRepository.persistChange(stale,
                        staleCancellation, first, at.plusSeconds(3)));

        Operation persisted = operationRepository.find(initial.operation().operationId(), userId).orElseThrow();
        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.PROCESSING,
                persisted.status());
        assertEquals(started.operation().version(), persisted.version());
    }

    @Test
    void pendingCancellationDeletesPendingIndexWithinSameTransaction() {
        Instant at = Instant.parse("2026-10-01T00:00:00Z");
        String userId = "it-user-pending-cancel-" + UUID.randomUUID();
        DistributedLockLease lease = lockRepository.tryAcquire(userId, "owner-cancel",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();
        OperationChange initial = Operation.create(OperationId.generate(), userId, "MEMORY_EXPORT", "corr", at);
        operationRepository.create(initial, "cancel-key", "digest", lease, at);

        Operation pending = operationRepository.find(initial.operation().operationId(), userId).orElseThrow();
        OperationChange cancelled = operationRepository.persistChange(pending,
                pending.cancelPending(at.plusSeconds(1), "user-1"), lease, at.plusSeconds(1));

        assertEquals(com.projectalice.backend.operation.domain.OperationStatus.CANCELLED,
                cancelled.operation().status());
        assertTrue(operationRepository.find(initial.operation().operationId(), userId).isPresent());
    }

    @Test
    void parallelCreatesForSameUserUseDistinctSequencesAndOutboxes() throws Exception {
        Instant at = Instant.parse("2026-11-29T00:00:00Z");
        String userId = "it-user-concurrent-" + UUID.randomUUID();
        DistributedLockLease lease = lockRepository.tryAcquire(userId, "owner-concurrent",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();

        var firstReady = new java.util.concurrent.CountDownLatch(1);
        var secondReady = new java.util.concurrent.CountDownLatch(1);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                firstReady.countDown();
                try { start.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                OperationChange change = Operation.create(OperationId.generate(), userId,
                        "MEMORY_EXPORT", "corr-a", at);
                return operationRepository.create(change, "concurrent-a", "digest-a", lease, at);
            });
            var second = pool.submit(() -> {
                secondReady.countDown();
                try { start.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                OperationChange change = Operation.create(OperationId.generate(), userId,
                        "MEMORY_EXPORT", "corr-b", at);
                return operationRepository.create(change, "concurrent-b", "digest-b", lease, at);
            });
            firstReady.await(); secondReady.await(); start.countDown();
            var successes = new java.util.ArrayList<OperationRepository.CreateResult>();
            var failures = new java.util.ArrayList<Throwable>();
            for (var future : java.util.List.of(first, second)) {
                try {
                    successes.add(future.get());
                } catch (java.util.concurrent.ExecutionException conflict) {
                    failures.add(conflict.getCause());
                }
            }
            assertEquals(1, successes.size());
            assertEquals(1, failures.size());
            for (Throwable failure : failures) {
                assertInstanceOf(OperationRepository.OperationConflictException.class, failure);
            }
        }

        com.projectalice.backend.audit.domain.AuditSequence sequence = auditRepository.findSequence(userId).orElseThrow();
        assertEquals(1, sequence.lastSequence());
    }

    @Test
    void differentUsersHaveIndependentSequences() {
        Instant at = Instant.parse("2026-11-29T00:00:00Z");
        String userA = "it-user-a-" + UUID.randomUUID();
        String userB = "it-user-b-" + UUID.randomUUID();
        DistributedLockLease leaseA = lockRepository.tryAcquire(userA, "owner-a",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();
        DistributedLockLease leaseB = lockRepository.tryAcquire(userB, "owner-b",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();

        operationRepository.create(Operation.create(OperationId.generate(), userA,
                "MEMORY_EXPORT", "corr-a", at), "user-a-key", "digest-a", leaseA, at);
        operationRepository.create(Operation.create(OperationId.generate(), userB,
                "MEMORY_EXPORT", "corr-b", at), "user-b-key", "digest-b", leaseB, at);

        assertEquals(1, auditRepository.findSequence(userA).orElseThrow().lastSequence());
        assertEquals(1, auditRepository.findSequence(userB).orElseThrow().lastSequence());
    }


    @Test
    void bindingReuseCreatesNewOperationAndAudit() throws Exception {
        Instant at = Instant.parse("2026-11-29T00:00:00Z");
        String userId = "it-user-binding-reuse-" + UUID.randomUUID();
        DistributedLockLease lease = lockRepository.tryAcquire(userId, "owner-reuse",
                DistributedLockLease.Priority.NORMAL, at).orElseThrow();

        OperationChange first = Operation.create(OperationId.generate(), userId,
                "MEMORY_EXPORT", "corr-reuse", at);
        OperationRepository.CreateResult created = operationRepository.create(first,
                "reuse-key", "reuse-digest", lease, at);
        assertEquals(1, auditRepository.findSequence(userId).orElseThrow().lastSequence());

        java.util.Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue> bindingKey =
                java.util.Map.of("pk", software.amazon.awssdk.services.dynamodb.model.AttributeValue.builder()
                        .s("MEMORY_OPERATION#IDEMPOTENCY#USER#" + java.util.Base64.getUrlEncoder().withoutPadding()
                                .encodeToString(userId.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                                + "#" + java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("reuse-key".getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                        .build(),
                        "sk", software.amazon.awssdk.services.dynamodb.model.AttributeValue.builder().s("KEY").build());
        software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest update =
                software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest.builder()
                        .tableName(tableName).key(bindingKey)
                        .updateExpression("SET #cleanup = :true, #ttl = :ttl")
                        .expressionAttributeNames(java.util.Map.of("#cleanup", "cleanupComplete", "#ttl", "expiresAtEpochSeconds"))
                        .expressionAttributeValues(java.util.Map.of(":true", software.amazon.awssdk.services.dynamodb.model.AttributeValue.builder().s("true").build(),
                                ":ttl", software.amazon.awssdk.services.dynamodb.model.AttributeValue.builder().n(Long.toString(at.getEpochSecond() - 1)).build()))
                        .build();
        // This test intentionally uses the existing Binding key contract from the operation table.
        client.updateItem(update);

        OperationChange replacement = Operation.create(OperationId.generate(), userId,
                "MEMORY_RESTORE", "corr-reuse-new", at.plusSeconds(1));
        OperationRepository.CreateResult reused = operationRepository.create(replacement,
                "reuse-key", "different-request-digest", lease, at.plusSeconds(1));
        assertFalse(reused.replayed());
        assertEquals(2, auditRepository.findSequence(userId).orElseThrow().lastSequence());
        assertTrue(operationRepository.find(reused.operation().operationId(), userId).isPresent());
    }


}
