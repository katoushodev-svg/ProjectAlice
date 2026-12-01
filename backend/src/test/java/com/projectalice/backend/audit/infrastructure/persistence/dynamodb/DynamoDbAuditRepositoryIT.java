package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.application.port.AuditRepository;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

class DynamoDbAuditRepositoryIT {
    private static final GenericContainer<?> DYNAMODB =
            new GenericContainer<>("amazon/dynamodb-local:3.3.0")
                    .withExposedPorts(8000)
                    .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));

    private static DynamoDbClient client;
    private static String coordinationTable;
    private static String eventTable;
    private static DynamoDbAuditRepository repository;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        coordinationTable = "alice-audit-coordination-" + UUID.randomUUID();
        eventTable = "alice-audit-event-" + UUID.randomUUID();
        createTable(coordinationTable);
        createTable(eventTable);
        repository = new DynamoDbAuditRepository(client,
                new AuditTableNames(eventTable, coordinationTable));
    }

    @BeforeEach
    void clearTables() {
        for (String table : java.util.List.of(coordinationTable, eventTable)) {
            var page = client.scan(r -> r.tableName(table));
            for (java.util.Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue> item : page.items()) {
                client.deleteItem(r -> r.tableName(table).key(java.util.Map.of("pk", item.get("pk"), "sk", item.get("sk"))));
            }
        }
    }

    private static void createTable(String table) {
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
            try { client.deleteTable(r -> r.tableName(coordinationTable)); } catch (RuntimeException ignored) {}
            try { client.deleteTable(r -> r.tableName(eventTable)); } catch (RuntimeException ignored) {}
            client.close();
        }
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test
    void sequenceOutboxCursorAndEventPersistSeparately() {
        String userId = "audit-user-" + UUID.randomUUID();
        Instant at = Instant.parse("2026-10-01T00:00:00Z");

        software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest createRequest =
                software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest.builder()
                        .transactItems(repository.sequenceCreateAction(userId, 1),
                                repository.outboxPutAction(new AuditOutbox(
                                        UUID.randomUUID().toString(), userId, 1,
                                        "OPERATION_CREATED", "INFO", at, 1,
                                        "{\"operationId\":\"operation-1\"}", AuditOutboxStatus.PENDING,
                                        0, null, null, 0, null, null, at)))
                        .build();
        client.transactWriteItems(createRequest);

        assertEquals(1, repository.findSequence(userId).orElseThrow().lastSequence());
        assertTrue(repository.findOutbox(userId, 1,
                repository.findOutbox(userId, 1,
                        createRequest.transactItems().get(1).put().item().get("eventId").s())
                        .orElseThrow().eventId()).isPresent());

        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent(
                UUID.randomUUID().toString(), userId, 1, "OPERATION_CREATED", "INFO",
                "SYSTEM", userId, "OPERATION", "operation-1", "operation-1", null,
                "corr-1", at, 1, AuditEventHashV1.payloadV1("operation-1", "corr-1"), null, null));
        assertTrue(repository.saveEventIfAbsent(event));
        assertFalse(repository.saveEventIfAbsent(event));
        assertTrue(repository.findEvent(userId, at, event.eventId()).isPresent());
    }


    @Test
    void pagesOverOneHundredItemsWithoutDuplicatesOrGaps() {
        String userId = "audit-paging-" + UUID.randomUUID();
        Instant at = Instant.parse("2026-11-29T00:00:00Z");

        java.util.Set<String> registered = new java.util.LinkedHashSet<>();
        for (int i = 1; i <= 205; i++) {
            String eventId;
            do {
                eventId = "event-" + i + "-" + UUID.randomUUID();
            } while (DynamoDbAuditKeys.outboxShard(eventId) != 0);

            AuditOutbox outbox = new AuditOutbox(eventId, userId, i,
                    "OPERATION_CREATED", "INFO", at, 1,
                    "{\"operationId\":\"operation-" + i + "\"}",
                    AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, at);
            registered.add(eventId);
            client.putItem(software.amazon.awssdk.services.dynamodb.model.PutItemRequest.builder()
                    .tableName(coordinationTable)
                    .item(DynamoDbAuditMapper.outboxItem(outbox)).build());
        }

        java.util.List<Integer> pageSizes = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        AuditRepository.OpaquePageCursor cursor = null;
        do {
            AuditRepository.OutboxPage page = repository.pageOutboxShard(0, 100, cursor);
            pageSizes.add(page.items().size());
            for (AuditOutbox outbox : page.items()) {
                assertTrue(seen.add(outbox.eventId()), "duplicate event: " + outbox.eventId());
            }
            cursor = page.nextCursor();
        } while (cursor != null);

        assertEquals(java.util.List.of(100, 100, 5), pageSizes);
        assertEquals(205, seen.size());
        assertEquals(registered, seen);
    }

    @Test
    void cursorAdvanceRejectsGap() {
        String userId = "audit-cursor-" + UUID.randomUUID();
        software.amazon.awssdk.services.dynamodb.model.Update update =
                software.amazon.awssdk.services.dynamodb.model.Update.builder()
                        .tableName(coordinationTable)
                        .key(DynamoDbAuditKeys.cursorKey(userId))
                        .updateExpression("SET #lastDeliveredSequence = :sequence, #version = :version, #itemType = :itemType, #userId = :userId")
                        .expressionAttributeNames(java.util.Map.of("#lastDeliveredSequence", "lastDeliveredSequence", "#version", "version", "#itemType", "itemType", "#userId", "userId"))
                        .expressionAttributeValues(java.util.Map.of(":sequence", DynamoDbAuditKeys.n(0), ":version", DynamoDbAuditKeys.n(1), ":itemType", DynamoDbAuditKeys.s("AUDIT_DELIVERY_CURSOR"), ":userId", DynamoDbAuditKeys.s(userId)))
                        .build();
        client.updateItem(software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest.builder()
                .tableName(update.tableName()).key(update.key()).updateExpression(update.updateExpression())
                .expressionAttributeNames(update.expressionAttributeNames()).expressionAttributeValues(update.expressionAttributeValues()).build());

        AuditDeliveryCursor cursor = repository.findCursor(userId).orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(2));
        assertEquals(1, cursor.advance(1).lastDeliveredSequence());
    }
}
