package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.application.DeviceCredentialDigestKeyProvider;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import java.time.Duration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

class DynamoDbSecurityIdentityRepositoryIT {
    private static final GenericContainer<?> DYNAMODB = new GenericContainer<>("amazon/dynamodb-local:3.3.0")
            .withExposedPorts(8000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static final String OWNER = "10000000-0000-4000-8000-000000000001";
    private static final Instant NOW = Instant.parse("2026-12-06T01:02:03Z");
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final List<String> TABLES = new ArrayList<>();
    private static DynamoDbClient client;

    @BeforeAll static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy"))).build();
    }

    @BeforeEach void prepare() {
        for (int i = 0; i < 4; i++) {
            String table = "session-it-" + i + "-" + UUID.randomUUID().toString().substring(0, 8);
            TABLES.add(table); createTable(table);
        }
    }

    @AfterAll static void stop() {
        if (client != null) {
            for (String table : TABLES) try { client.deleteTable(r -> r.tableName(table)); } catch (RuntimeException ignored) { }
            client.close();
        }
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test void issuedSessionIsDigestOnlyAndBoundDeviceRotateInvalidatesOnlyItsSessions() throws Exception {
        String memory = TABLES.get(TABLES.size() - 4), security = TABLES.get(TABLES.size() - 3);
        var auditTables = new AuditTableNames(TABLES.get(TABLES.size() - 2), TABLES.get(TABLES.size() - 1));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        DeviceCredentialDigestKeyProvider keys = new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "1",
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", KEY));
        var devices = new AllowedDeviceCredentialService(new DynamoDbAllowedDeviceCredentialRepository(client, memory,
                new DynamoDbAuditActionFactory(client, auditTables), clock, OWNER), keys,
                new HmacSha256DeviceCredentialDigester(keys), clock);
        var firstDevice = devices.issue("first device");
        var secondDevice = devices.issue("second device");
        var sessions = new DynamoDbSecurityIdentityRepository(client, security, memory,
                new DynamoDbAuditActionFactory(client, auditTables), clock);
        var firstSession = sessions.issueSession(OWNER, firstDevice.device().deviceId(), firstDevice.device().credentialVersion());
        var secondSession = sessions.issueSession(OWNER, secondDevice.device().deviceId(), secondDevice.device().credentialVersion());

        assertEquals(NOW.plusSeconds(12 * 60 * 60), firstSession.expiresAt());
        assertEquals(32, Base64.getUrlDecoder().decode(firstSession.token()).length);
        var firstItem = get(security, "USER#" + OWNER, "SESSION#" + firstSession.sessionId());
        assertEquals(firstDevice.device().deviceId().value(), firstItem.get("deviceId").s());
        assertEquals("1", firstItem.get("credentialVersion").n());
        assertEquals(32, firstItem.get("tokenHash").b().asByteArray().length);
        assertFalse(firstItem.containsKey("token"));
        assertFalse(firstItem.values().stream().anyMatch(v -> firstSession.token().equals(v.s())));
        assertNotNull(sessions.authenticate(firstSession.token()));
        assertTrue(client.scan(r -> r.tableName(security).consistentRead(true)).items().stream()
                .flatMap(i -> i.values().stream()).noneMatch(v -> firstSession.token().equals(v.s())));

        devices.rotate(firstDevice.device().deviceId());
        assertNull(sessions.authenticate(firstSession.token()));
        assertNotNull(sessions.authenticate(secondSession.token()));
        var secondOwner = sessions.authenticate(secondSession.token());
        sessions.revokeSession(secondOwner, "LOGOUT");
        assertNull(sessions.authenticate(secondSession.token()));

        var events = client.scan(r -> r.tableName(auditTables.coordinationTableName()).consistentRead(true)).items();
        assertTrue(events.stream().anyMatch(i -> "AUDIT_OUTBOX".equals(i.get("itemType").s())));
    }

    private static Map<String, AttributeValue> get(String table, String pk, String sk) {
        return client.getItem(r -> r.tableName(table).key(Map.of("pk", AttributeValue.builder().s(pk).build(),
                "sk", AttributeValue.builder().s(sk).build())).consistentRead(true)).item();
    }

    private static void createTable(String table) {
        client.createTable(CreateTableRequest.builder().tableName(table)
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build()).build());
    }
}
