package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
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
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

class DynamoDbAuditClaimRepositoryIT {
    private static final GenericContainer<?> DYNAMODB = new GenericContainer<>("amazon/dynamodb-local:3.3.0")
            .withExposedPorts(8000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static DynamoDbClient client;
    private static DynamoDbAuditRepository repository;
    private static String table;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        table = "audit-claim-" + UUID.randomUUID();
        client.createTable(r -> r.tableName(table)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()));
        client.waiter().waitUntilTableExists(r -> r.tableName(table));
        repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", table));
    }

    @AfterAll
    static void stop() {
        if (client != null) client.close();
        DYNAMODB.stop();
    }

    @Test
    void simultaneousInitialClaimsAllowOnlyOneEpochIncrement() throws Exception {
        AuditOutbox observed = pending();
        put(observed);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> {
                ready.countDown();
                start.await();
                return repository.claimInitial(observed, UUID.randomUUID(), NOW);
            });
            var b = executor.submit(() -> {
                ready.countDown();
                start.await();
                return repository.claimInitial(observed, UUID.randomUUID(), NOW);
            });
            ready.await();
            start.countDown();
            var outcomes = java.util.List.of(a.get().outcome(), b.get().outcome());
            assertEquals(1, outcomes.stream().filter(o -> o == UpdateOutcome.APPLIED).count());
            assertEquals(1, outcomes.stream().filter(o -> o == UpdateOutcome.NOT_ELIGIBLE).count());
        }
        AuditOutbox saved = read(observed);
        assertEquals(AuditOutboxStatus.PROCESSING, saved.status());
        assertEquals(1, saved.claimEpoch());
        assertEquals(0, saved.attemptCount());
        assertEquals("DELIVERY", purpose(observed));
    }

    @Test
    void renewedLeaseRejectsStaleReclaimThenReclaimFencesOldHeartbeat() {
        AuditOutbox observed = pending();
        put(observed);
        var claim = repository.claimInitial(observed, UUID.randomUUID(), NOW).value();
        AuditOutbox stale = read(observed);
        var renewed = repository.heartbeat(claim, NOW.plusSeconds(20));
        assertEquals(UpdateOutcome.APPLIED, renewed.outcome());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.reclaimExpiredForReconciliation(
                stale, UUID.randomUUID(), NOW.plusSeconds(60)).outcome());
        AuditOutbox current = read(observed);
        var reclaim = repository.reclaimExpiredForReconciliation(current, UUID.randomUUID(), NOW.plusSeconds(80));
        assertEquals(UpdateOutcome.APPLIED, reclaim.outcome());
        assertEquals(2, reclaim.value().epoch());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.heartbeat(renewed.value(), NOW.plusSeconds(21)).outcome());
        AuditOutbox saved = read(observed);
        assertEquals(2, saved.claimEpoch());
        assertEquals(0, saved.attemptCount());
        assertEquals(reclaim.value().ownerId().toString(), saved.claimOwnerId());
        assertEquals("RECONCILIATION", purpose(observed));
    }

    @Test
    void reclaimAfterFiveAttemptsRetainsCountAndAllowsReconciliationHeartbeat() {
        AuditOutbox initial = pending();
        AuditOutbox observed = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
                initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
                AuditOutboxStatus.PROCESSING, 5, null, UUID.randomUUID().toString(), 9, NOW, null, NOW);
        put(observed);
        var claim = repository.reclaimExpiredForReconciliation(observed, UUID.randomUUID(), NOW);
        assertEquals(UpdateOutcome.APPLIED, claim.outcome());
        var heartbeat = repository.heartbeatReconciliation(claim.value(), NOW.plusSeconds(20));
        assertEquals(UpdateOutcome.APPLIED, heartbeat.outcome());
        AuditOutbox saved = read(observed);
        assertEquals(5, saved.attemptCount());
        assertEquals(10, saved.claimEpoch());
        assertEquals(NOW.plusSeconds(80), saved.leaseExpiresAt());
        assertEquals("RECONCILIATION", purpose(observed));
    }

    @Test
    void dueRetryClaimConsumesOneSlotAndRejectsStaleObservation() {
        AuditOutbox initial = pending();
        AuditOutbox waiting = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
                initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
                AuditOutboxStatus.RETRY_WAIT, 4, NOW, null, 3, null, "ThrottlingError", NOW, null, "DELIVERY");
        put(waiting);
        var claim = repository.claimRetry(waiting, UUID.randomUUID(), NOW);
        assertEquals(UpdateOutcome.APPLIED, claim.outcome());
        assertEquals(4, claim.value().epoch());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimRetry(waiting, UUID.randomUUID(), NOW).outcome());
        AuditOutbox saved = read(waiting);
        assertEquals(AuditOutboxStatus.PROCESSING, saved.status());
        assertEquals(5, saved.attemptCount());
        assertEquals(4, saved.claimEpoch());
        assertEquals("DELIVERY", purpose(waiting));
    }

        @Test
        void deliveryThenRepeatedReconciliationAlwaysPreservesAttemptAndFencesDelivery() {
        AuditOutbox initial = pending();
        put(initial);
        var delivery = repository.claimInitial(initial, UUID.randomUUID(), NOW).value();
        assertDeliveryCondition(initial, delivery, true);
        var first = repository.reclaimExpiredForReconciliation(read(initial), UUID.randomUUID(), NOW.plusSeconds(60));
        assertEquals(UpdateOutcome.APPLIED, first.outcome());
        assertEquals("RECONCILIATION", purpose(initial));
        assertDeliveryCondition(initial, delivery, false);
        Claim forged = new Claim(first.value().ref(), first.value().ownerId(), first.value().epoch(), first.value().leaseExpiresAt());
        assertDeliveryCondition(initial, forged, false);
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.heartbeat(forged, NOW.plusSeconds(61)).outcome());
        var second = repository.reclaimExpiredForReconciliation(read(initial), UUID.randomUUID(), NOW.plusSeconds(120));
        assertEquals(UpdateOutcome.APPLIED, second.outcome());
        assertEquals("RECONCILIATION", purpose(initial));
        assertEquals(3, read(initial).claimEpoch());
        assertEquals(0, read(initial).attemptCount());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE,
            repository.heartbeatReconciliation(first.value(), NOW.plusSeconds(61)).outcome());
        }

        @Test
        void retryPreservesDeliveryPurposeAndConsumesExactlyOneSlot() {
        AuditOutbox initial = pending();
        AuditOutbox waiting = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
            initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
            AuditOutboxStatus.RETRY_WAIT, 4, NOW, null, 3, null, "TransactionConflict", NOW);
        put(waiting, "DELIVERY");
        var result = repository.claimRetry(waiting, UUID.randomUUID(), NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals("DELIVERY", purpose(waiting));
        assertEquals(5, read(waiting).attemptCount());
        assertDeliveryCondition(waiting, result.value(), true);
        var reclaimed = repository.reclaimExpiredForReconciliation(read(waiting), UUID.randomUUID(), NOW.plusSeconds(60));
        assertEquals(UpdateOutcome.APPLIED, reclaimed.outcome());
        assertEquals(5, read(waiting).attemptCount());
        assertEquals("RECONCILIATION", purpose(waiting));
        }

        @Test
        void legacyProcessingDoesNotGrantDeliveryButMayBeFencedForReconciliation() {
        AuditOutbox initial = pending();
        UUID owner = UUID.randomUUID();
        AuditOutbox legacy = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
            initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
            AuditOutboxStatus.PROCESSING, 2, null, owner.toString(), 4, NOW.plusSeconds(60), null, NOW);
        put(legacy);
        Claim forged = new Claim(new com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef(
            legacy.userId(), legacy.sequence(), legacy.eventId()), owner, 4, legacy.leaseExpiresAt());
        assertDeliveryCondition(legacy, forged, false);
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.heartbeat(forged, NOW.plusSeconds(1)).outcome());
        assertEquals(UpdateOutcome.APPLIED, repository.reclaimExpiredForReconciliation(
            legacy, UUID.randomUUID(), NOW.plusSeconds(60)).outcome());
        assertEquals("RECONCILIATION", purpose(legacy));
        assertEquals(2, read(legacy).attemptCount());
        }

        @Test
        void unknownPurposeAndUnknownRetryCodesNeverChangeStoredItem() {
        AuditOutbox initial = pending();
        AuditOutbox expired = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
            initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
            AuditOutboxStatus.PROCESSING, 2, null, UUID.randomUUID().toString(), 4, NOW, null, NOW);
        put(expired, "FUTURE_PURPOSE");
        var before = raw(expired);
        assertEquals(UpdateOutcome.NOT_ELIGIBLE,
            repository.reclaimExpiredForReconciliation(expired, UUID.randomUUID(), NOW).outcome());
        assertEquals(before, raw(expired));
        for (String code : new String[] {"AUDIT_CLASSIFICATION_UNKNOWN", "AUDIT_TRANSACTION_RESULT_UNKNOWN",
            "AUDIT_INTEGRITY_REVIEW_REQUIRED", "FUTURE_ERROR"}) {
            AuditOutbox base = pending();
            AuditOutbox waiting = new AuditOutbox(base.eventId(), base.userId(), base.sequence(), base.eventType(),
                base.severity(), base.timestamp(), base.schemaVersion(), base.payload(), AuditOutboxStatus.RETRY_WAIT,
                2, NOW, null, 4, null, code, NOW);
            put(waiting, "DELIVERY");
            var unchanged = raw(waiting);
            assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimRetry(waiting, UUID.randomUUID(), NOW).outcome());
            assertEquals(unchanged, raw(waiting));
        }
        }

        @Test
        void changedPurposeBetweenStrongReadAndWriteRejectsClaim() {
        AuditOutbox initial = pending();
        AuditOutbox expired = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
            initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
            AuditOutboxStatus.PROCESSING, 5, null, UUID.randomUUID().toString(), 7, NOW, null, NOW);
        put(expired, "DELIVERY");
        DynamoDbClient racingClient = mock(DynamoDbClient.class, withSettings().defaultAnswer(org.mockito.AdditionalAnswers.delegatesTo(client)));
        doAnswer(invocation -> {
            var response = client.getItem((GetItemRequest) invocation.getArgument(0));
            client.updateItem(r -> r.tableName(table).key(DynamoDbAuditKeys.outboxKey(
                expired.userId(), expired.sequence(), expired.eventId()))
                .updateExpression("SET claimPurpose = :purpose")
                .expressionAttributeValues(Map.of(":purpose", DynamoDbAuditKeys.s("RECONCILIATION"))));
            return response;
        }).when(racingClient).getItem(any(GetItemRequest.class));
        var racingRepository = new DynamoDbAuditRepository(racingClient, new AuditTableNames("events", table));
        assertEquals(UpdateOutcome.NOT_ELIGIBLE,
            racingRepository.reclaimExpiredForReconciliation(expired, UUID.randomUUID(), NOW).outcome());
        assertEquals("RECONCILIATION", purpose(expired));
        assertEquals(7, read(expired).claimEpoch());
        assertEquals(5, read(expired).attemptCount());
        }

    private static AuditOutbox pending() {
        return new AuditOutbox(UUID.randomUUID().toString(), "user", 1, "OPERATION_CREATED", "INFO", NOW,
                1, "{}", AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW, null, "DELIVERY");
    }

    @Test
    void reconciliationPurposeCannotBecomeDeliveryThroughRetryClaim() {
        AuditOutbox initial = pending();
        AuditOutbox waiting = new AuditOutbox(initial.eventId(), initial.userId(), initial.sequence(),
                initial.eventType(), initial.severity(), initial.timestamp(), initial.schemaVersion(), initial.payload(),
                AuditOutboxStatus.RETRY_WAIT, 1, NOW, null, 3, null, "ThrottlingError", NOW,
                null, "RECONCILIATION");
        put(waiting);
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimRetry(waiting, UUID.randomUUID(), NOW).outcome());
        assertEquals(waiting, read(waiting));
    }

    @Test
    void holdRetryWaitCanBeFencedWithoutIncreasingAttemptsEvenBeforeOldLeaseExpires() {
        AuditOutbox base = pending();
        UUID oldOwner = UUID.randomUUID();
        AuditOutbox held = new AuditOutbox(base.eventId(), base.userId(), base.sequence(), base.eventType(),
                base.severity(), base.timestamp(), base.schemaVersion(), base.payload(), AuditOutboxStatus.RETRY_WAIT,
                5, null, oldOwner.toString(), 4, NOW.plusSeconds(20), "AUDIT_TRANSACTION_RESULT_UNKNOWN", NOW,
                null, "DELIVERY");
        put(held);

        var result = repository.reclaimExpiredForReconciliation(held, UUID.randomUUID(), NOW);

        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(5, read(held).attemptCount());
        assertEquals(5, read(held).claimEpoch());
        assertEquals("RECONCILIATION", purpose(held));
    }

    private static void put(AuditOutbox outbox) {
        client.putItem(r -> r.tableName(table).item(DynamoDbAuditMapper.outboxItem(outbox)));
    }

    private static void put(AuditOutbox outbox, String purpose) {
        var item = new HashMap<>(DynamoDbAuditMapper.outboxItem(outbox));
        item.put("claimPurpose", DynamoDbAuditKeys.s(purpose));
        client.putItem(r -> r.tableName(table).item(item));
    }

    private static Map<String, AttributeValue> raw(AuditOutbox outbox) {
        return client.getItem(r -> r.tableName(table).consistentRead(true)
                .key(DynamoDbAuditKeys.outboxKey(outbox.userId(), outbox.sequence(), outbox.eventId()))).item();
    }

    private static String purpose(AuditOutbox outbox) {
        return raw(outbox).get("claimPurpose").s();
    }

    private static void assertDeliveryCondition(AuditOutbox outbox, Claim claim, boolean succeeds) {
        ConditionCheck check = ConditionCheck.builder().tableName(table)
                .key(DynamoDbAuditKeys.outboxKey(outbox.userId(), outbox.sequence(), outbox.eventId()))
                .conditionExpression("#status = :processing AND claimOwnerId = :owner AND claimEpoch = :epoch"
                        + " AND leaseExpiresAtEpochMillis = :lease AND claimPurpose = :delivery")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(":processing", DynamoDbAuditKeys.s("PROCESSING"),
                        ":owner", DynamoDbAuditKeys.s(claim.ownerId().toString()),
                        ":epoch", DynamoDbAuditKeys.n(claim.epoch()),
                        ":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli()),
                        ":delivery", DynamoDbAuditKeys.s("DELIVERY"))).build();
        var action = TransactWriteItem.builder().conditionCheck(check).build();
        if (succeeds) client.transactWriteItems(r -> r.transactItems(action));
        else assertThrows(TransactionCanceledException.class, () -> client.transactWriteItems(r -> r.transactItems(action)));
    }

    private static AuditOutbox read(AuditOutbox outbox) {
        return repository.findOutbox(outbox.userId(), outbox.sequence(), outbox.eventId()).orElseThrow();
    }
}
