package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditKeys;
import com.projectalice.backend.security.application.AllowedDeviceCredentialRepository;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.application.DeviceCredentialDigestKeyProvider;
import com.projectalice.backend.security.application.DeviceCredentialDigester;
import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

class DynamoDbAllowedDeviceCredentialRepositoryIT {
    private static final GenericContainer<?> DYNAMODB = new GenericContainer<>("amazon/dynamodb-local:3.3.0")
            .withExposedPorts(8000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static final String OWNER = "10000000-0000-4000-8000-000000000001";
    private static final Instant NOW = Instant.parse("2026-12-06T01:02:03Z");
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static DynamoDbClient client;
    private static String memoryTable;
    private static String failingMemoryTable;
    private static String eventTable;
    private static String auditCoordinationTable;
    private static AuditTableNames auditTables;
    private static DeviceCredentialDigestKeyProvider keys;
    private static DeviceCredentialDigester digester;
    private static AllowedDeviceCredentialRepository repository;
    private static AllowedDeviceCredentialService service;

    @BeforeAll static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy"))).build();
        keys = new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "1",
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", KEY));
        digester = new HmacSha256DeviceCredentialDigester(keys);
    }

    @BeforeEach void prepareTables() {
        memoryTable = tableName("memory"); failingMemoryTable = tableName("memory-fail");
        eventTable = tableName("audit-event"); auditCoordinationTable = tableName("audit-coordination");
        createTable(memoryTable); createTable(failingMemoryTable); createTable(eventTable); createTable(auditCoordinationTable);
        auditTables = new AuditTableNames(eventTable, auditCoordinationTable);
        repository = new DynamoDbAllowedDeviceCredentialRepository(client, memoryTable,
                new DynamoDbAuditActionFactory(client, auditTables), Clock.fixed(NOW, ZoneOffset.UTC), OWNER);
        service = new AllowedDeviceCredentialService(repository, keys, digester, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterAll static void stop() {
        if (client != null) {
            for (String table : List.of(memoryTable, failingMemoryTable, eventTable, auditCoordinationTable)) {
                try { client.deleteTable(r -> r.tableName(table)); } catch (RuntimeException ignored) { }
            }
            client.close();
        }
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test void issueVerifiesTokenPersistsOnlyDigestAndWritesAuditAtomically() {
        var issued = service.issue("Personal Mac mini");
        assertEquals(32, Base64.getUrlDecoder().decode(issued.token()).length);
        assertEquals(1, issued.device().credentialVersion().value());
        Map<String, AttributeValue> metadata = get(memoryTable,
                "DEVICE_CREDENTIAL#ID#" + issued.device().deviceId().value(), "META");
        assertEquals("ALLOWED_DEVICE_CREDENTIAL", metadata.get("itemType").s());
        assertEquals("ACTIVE", metadata.get("status").s());
        assertEquals(1, Integer.parseInt(metadata.get("credentialVersion").n()));
        assertEquals(43, metadata.get("tokenDigest").s().length());
        assertNotEquals(issued.token(), metadata.get("tokenDigest").s());
        assertFalse(client.scan(ScanRequest.builder().tableName(memoryTable).consistentRead(true).build()).items().stream()
                .flatMap(item -> item.values().stream()).anyMatch(v -> issued.token().equals(v.s())));
        assertEquals(issued.device().deviceId(), service.authenticate(issued.token()).orElseThrow().deviceId());
        assertTrue(service.authenticate("not-a-token").isEmpty());
        assertEquals(1, service.listActive().size());
        assertEquals("1", get(auditCoordinationTable,
                DynamoDbAuditKeys.sequenceKey(OWNER).get("pk").s(),
                DynamoDbAuditKeys.sequenceKey(OWNER).get("sk").s()).get("lastSequence").n());
    }

    @Test void rotateKeepsDeviceIdIncrementsVersionAndRejectsOldToken() {
        var first = service.issue("Rotate target");
        var rotated = service.rotate(first.device().deviceId());
        assertEquals(first.device().deviceId(), rotated.device().deviceId());
        assertEquals(2, rotated.device().credentialVersion().value());
        assertTrue(service.authenticate(first.token()).isEmpty());
        assertEquals(rotated.device().deviceId(), service.authenticate(rotated.token()).orElseThrow().deviceId());
        assertEquals(1, service.listActive().size());
    }

    @Test void revokeRemovesLocatorAndDirectoryAndDoesNotReactivateDevice() {
        var issued = service.issue("Revoke target");
        service.revoke(issued.device().deviceId(), "USER_REQUEST");
        assertTrue(service.authenticate(issued.token()).isEmpty());
        var metadata = get(memoryTable, "DEVICE_CREDENTIAL#ID#" + issued.device().deviceId().value(), "META");
        assertEquals("REVOKED", metadata.get("status").s());
        assertFalse(metadata.containsKey("tokenDigest"));
        assertTrue(get(memoryTable, "DEVICE_CREDENTIAL#DIRECTORY#ACTIVE", "DEVICE#" + issued.device().deviceId().value()).isEmpty());
        assertThrows(AllowedDeviceCredentialService.DeviceCredentialNotFoundException.class,
                () -> service.rotate(issued.device().deviceId()));
        assertThrows(AllowedDeviceCredentialService.DeviceCredentialNotFoundException.class,
                () -> service.revoke(issued.device().deviceId(), "USER_REQUEST"));
        byte[] reusedToken = new byte[32]; java.util.Arrays.fill(reusedToken, (byte) 5);
        var reused = new AllowedDeviceCredential(issued.device().deviceId(), "Revoke target",
                AllowedDeviceCredential.Status.ACTIVE, new DeviceCredentialVersion(1), NOW, null, null);
        assertThrows(DynamoDbAllowedDeviceCredentialRepository.DeviceCredentialConflictException.class,
                () -> repository.issue(reused, digester.digest(reusedToken, 1), 1));
    }

    @Test void competingRotationsUseExpectedVersionAndOnlyOneCommits() throws Exception {
        var issued = service.issue("Rotate race");
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> competeRotate(issued, "A", ready, start));
            var two = pool.submit(() -> competeRotate(issued, "B", ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            List<Boolean> outcomes = List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(Boolean::booleanValue).count());
        }
    }

    @Test void competingRevocationsUseExpectedVersionAndOnlyOneCommits() throws Exception {
        var issued = service.issue("Revoke race");
        var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> competeRevoke(issued.device().deviceId(), ready, start));
            var two = pool.submit(() -> competeRevoke(issued.device().deviceId(), ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            List<Boolean> outcomes = List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter(Boolean::booleanValue).count());
        }
    }

    @Test void concurrentIssueNeverExceedsTwentyActiveDevices() throws Exception {
        var ready = new CountDownLatch(12); var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(12)) {
            List<java.util.concurrent.Future<Boolean>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 24; i++) {
                int index = i;
                results.add(pool.submit(() -> {
                    ready.countDown(); start.await();
                    try { service.issue("Concurrent " + index); return true; }
                    catch (DynamoDbAllowedDeviceCredentialRepository.DeviceLimitReachedException full) { return false; }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            long issued = 0;
            for (var result : results) if (result.get(90, TimeUnit.SECONDS)) issued++;
            assertEquals(20, issued);
            assertEquals(20, service.listActive().size());
        }
    }

    @Test void auditFailureLeavesCredentialStateUnchanged() {
        DynamoDbClient auditFailingClient = failAuditOutboxTransactions();
        var failingRepository = new DynamoDbAllowedDeviceCredentialRepository(auditFailingClient, failingMemoryTable,
                new DynamoDbAuditActionFactory(auditFailingClient, auditTables), Clock.fixed(NOW, ZoneOffset.UTC), OWNER);
        var failingService = new AllowedDeviceCredentialService(failingRepository, keys, digester, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(AllowedDeviceCredentialService.DeviceCredentialUnavailableException.class,
                () -> failingService.issue("Audit failure target"));
        var directory = client.query(QueryRequest.builder().tableName(failingMemoryTable)
                .keyConditionExpression("pk = :pk AND begins_with(sk, :prefix)")
                .expressionAttributeValues(Map.of(":pk", s("DEVICE_CREDENTIAL#DIRECTORY#ACTIVE"), ":prefix", s("DEVICE#")))
                .consistentRead(true).build());
        assertTrue(directory.items().isEmpty());
        var rows = client.scan(ScanRequest.builder().tableName(failingMemoryTable).consistentRead(true).build()).items();
        assertTrue(rows.stream().noneMatch(row -> "ALLOWED_DEVICE_CREDENTIAL".equals(row.get("itemType").s())));
    }

    private boolean competeRotate(com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential issued,
            String discriminator, CountDownLatch ready, CountDownLatch start) throws Exception {
        var active = repository.findByDeviceId(issued.device().deviceId()).orElseThrow();
        ready.countDown(); start.await();
        byte[] bytes = new byte[32]; java.util.Arrays.fill(bytes, discriminator.getBytes(StandardCharsets.US_ASCII)[0]);
        String digest = digester.digest(bytes, 1);
        try {
            repository.rotate(issued.device().deviceId(), new DeviceCredentialVersion(active.credentialVersion().value()), digest, 1);
            return true;
        } catch (DynamoDbAllowedDeviceCredentialRepository.DeviceCredentialConflictException
                | software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException conflict) {
            return false;
        }
    }

    private boolean competeRevoke(DeviceId deviceId, CountDownLatch ready, CountDownLatch start) throws Exception {
        var active = repository.findByDeviceId(deviceId).orElseThrow();
        ready.countDown(); start.await();
        try {
            repository.revoke(deviceId, active.credentialVersion(), "USER_REQUEST");
            return true;
        } catch (DynamoDbAllowedDeviceCredentialRepository.DeviceCredentialConflictException conflict) {
            return false;
        }
    }

    private DynamoDbClient failAuditOutboxTransactions() {
        return (DynamoDbClient) java.lang.reflect.Proxy.newProxyInstance(DynamoDbClient.class.getClassLoader(),
                new Class<?>[] { DynamoDbClient.class }, (proxy, method, args) -> {
                    if ("transactWriteItems".equals(method.getName()) && args != null
                            && args[0] instanceof software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest request) {
                        for (var action : request.transactItems()) {
                            if (action.put() == null) continue;
                            var item = action.put().item();
                            String pk = item.containsKey("pk") ? item.get("pk").s() : null;
                            String sk = item.containsKey("sk") ? item.get("sk").s() : null;
                            if (pk != null && pk.startsWith("SYSTEM#SECURITY#AUDIT#EVENT_ID#") && "RESERVATION".equals(sk)) {
                                client.putItem(r -> r.tableName(auditCoordinationTable).item(item));
                                break;
                            }
                        }
                    }
                    try { return method.invoke(client, args); }
                    catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                });
    }

    private static void createTable(String name) {
        client.createTable(CreateTableRequest.builder().tableName(name)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build());
        client.waiter().waitUntilTableExists(DescribeTableRequest.builder().tableName(name).build());
    }
    private static String tableName(String prefix) { return "alice-" + prefix + "-" + UUID.randomUUID(); }
    private static Map<String, AttributeValue> get(String table, String pk, String sk) {
        return client.getItem(r -> r.tableName(table).key(Map.of("pk", s(pk), "sk", s(sk))).consistentRead(true)).item();
    }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
}
