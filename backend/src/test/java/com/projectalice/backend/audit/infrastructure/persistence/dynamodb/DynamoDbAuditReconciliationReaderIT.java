package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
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
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;

class DynamoDbAuditReconciliationReaderIT {
    private static final GenericContainer<?> DYNAMODB = new GenericContainer<>("amazon/dynamodb-local:3.3.0")
            .withExposedPorts(8000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static final Instant AT = Instant.parse("2026-11-29T12:00:00Z");
    private static DynamoDbClient client;
    private static String events;
    private static String coordination;
    private static DynamoDbAuditReconciliationReader reader;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        events = "audit-snapshot-events-" + UUID.randomUUID();
        coordination = "audit-snapshot-coordination-" + UUID.randomUUID();
        createTable(events);
        createTable(coordination);
        reader = new DynamoDbAuditReconciliationReader(client, new AuditTableNames(events, coordination));
    }

    @AfterAll
    static void stop() {
        if (client != null) client.close();
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test
    void missingCursorRemainsAbsentAndOtherItemsAreMapped() {
        OutboxRef ref = ref();
        var empty = reader.read(ref, AT);
        assertTrue(empty.event().isEmpty());
        assertTrue(empty.outbox().isEmpty());
        assertTrue(empty.cursor().isEmpty());
        AuditEvent event = event(ref);
        AuditOutbox outbox = outbox(ref, AuditOutboxStatus.PROCESSING);
        client.putItem(r -> r.tableName(events).item(DynamoDbAuditMapper.eventItem(event)));
        client.putItem(r -> r.tableName(coordination).item(DynamoDbAuditMapper.outboxItem(outbox)));
        var snapshot = reader.read(ref, AT);
        assertEquals(event, snapshot.event().orElseThrow());
        assertEquals(outbox, snapshot.outbox().orElseThrow());
        assertTrue(snapshot.cursor().isEmpty());
    }

    @Test
    void concurrentAtomicWritesProduceOnlyWholeSnapshots() throws Exception {
        OutboxRef ref = ref();
        writeState(ref, false);
        var before = reader.read(ref, AT);
        assertTrue(before.event().isEmpty());
        assertEquals(AuditOutboxStatus.PROCESSING, before.outbox().orElseThrow().status());
        assertTrue(before.cursor().isEmpty());
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var writer = executor.submit(() -> {
                start.await();
                for (int i = 0; i < 80; i++) writeState(ref, (i & 1) == 0);
                return null;
            });
            start.countDown();
            for (int i = 0; i < 80; i++) {
                var snapshot = reader.read(ref, AT);
                boolean completed = snapshot.outbox().orElseThrow().status() == AuditOutboxStatus.COMPLETED;
                assertEquals(completed, snapshot.event().isPresent());
                assertEquals(completed, snapshot.cursor().isPresent());
                if (completed) {
                    assertEquals(event(ref), snapshot.event().orElseThrow());
                    assertEquals(new AuditDeliveryCursor(ref.userId(), 1, 1), snapshot.cursor().orElseThrow());
                }
            }
            writer.get();
        }
        writeState(ref, true);
        var after = reader.read(ref, AT);
        assertEquals(event(ref), after.event().orElseThrow());
        assertEquals(AuditOutboxStatus.COMPLETED, after.outbox().orElseThrow().status());
        assertEquals(new AuditDeliveryCursor(ref.userId(), 1, 1), after.cursor().orElseThrow());
    }

    private static void createTable(String table) {
        client.createTable(r -> r.tableName(table)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()));
        client.waiter().waitUntilTableExists(r -> r.tableName(table));
    }

    private static void writeState(OutboxRef ref, boolean completed) {
        TransactWriteItem eventAction = completed
                ? TransactWriteItem.builder().put(Put.builder().tableName(events).item(DynamoDbAuditMapper.eventItem(event(ref))).build()).build()
                : TransactWriteItem.builder().delete(Delete.builder().tableName(events).key(DynamoDbAuditKeys.eventKey(ref.userId(), AT, ref.eventId())).build()).build();
        TransactWriteItem outboxAction = TransactWriteItem.builder().put(Put.builder().tableName(coordination)
                .item(DynamoDbAuditMapper.outboxItem(outbox(ref, completed ? AuditOutboxStatus.COMPLETED : AuditOutboxStatus.PROCESSING))).build()).build();
        TransactWriteItem cursorAction = completed
                ? TransactWriteItem.builder().put(Put.builder().tableName(coordination)
                        .item(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(ref.userId(), 1, 1))).build()).build()
                : TransactWriteItem.builder().delete(Delete.builder().tableName(coordination).key(DynamoDbAuditKeys.cursorKey(ref.userId())).build()).build();
        client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(eventAction, outboxAction, cursorAction).build());
    }

    private static OutboxRef ref() {
        return new OutboxRef("user-" + UUID.randomUUID(), 1, UUID.randomUUID().toString());
    }

    private static AuditEvent event(OutboxRef ref) {
        return new AuditEvent(ref.eventId(), ref.userId(), 1, "OPERATION_CREATED", "INFO", "SYSTEM",
                null, null, null, null, null, null, AT, 1, "{}", null, null);
    }

    private static AuditOutbox outbox(OutboxRef ref, AuditOutboxStatus status) {
        return new AuditOutbox(ref.eventId(), ref.userId(), 1, "OPERATION_CREATED", "INFO", AT, 1,
                "{}", status, 0, null, "owner", 1, AT.plusSeconds(60), null, AT);
    }
}