package com.projectalice.backend.recovery.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

class DynamoDbDistributedLockRepositoryIT {
    private static final GenericContainer<?> DYNAMODB =
            new GenericContainer<>("amazon/dynamodb-local:3.3.0")
                    .withExposedPorts(8000)
                    .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)));
    private static DynamoDbClient client;
    private static String tableName;
    private static DynamoDbDistributedLockRepository repository;

    @BeforeAll
    static void start() {
        DYNAMODB.start();
        client = DynamoDbClient.builder()
                .endpointOverride(URI.create("http://" + DYNAMODB.getHost() + ":" + DYNAMODB.getMappedPort(8000)))
                .region(Region.AP_NORTHEAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("dummy", "dummy")))
                .build();
        tableName = "alice-lock-test-" + UUID.randomUUID();
        client.createTable(CreateTableRequest.builder().tableName(tableName)
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .attributeDefinitions(AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build())
                .provisionedThroughput(ProvisionedThroughput.builder().readCapacityUnits(5L).writeCapacityUnits(5L).build())
                .build());
        client.waiter().waitUntilTableExists(DescribeTableRequest.builder().tableName(tableName).build());
        repository = new DynamoDbDistributedLockRepository(client, tableName);
    }

    @AfterAll
    static void stop() {
        if (client != null) {
            try { client.deleteTable(r -> r.tableName(tableName)); } catch (RuntimeException ignored) { }
            client.close();
        }
        if (DYNAMODB.isRunning()) DYNAMODB.stop();
    }

    @Test
    void conditionalUpdatesAllowOnlyOneOfTwoConcurrentOwners() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var results = new ArrayList<java.util.Optional<DistributedLockLease>>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> contend(ready, start, "concurrent-user", "owner-a"));
            var two = pool.submit(() -> contend(ready, start, "concurrent-user", "owner-b"));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            results.add(one.get(10, TimeUnit.SECONDS));
            results.add(two.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, results.stream().filter(java.util.Optional::isPresent).count());
    }

    private java.util.Optional<DistributedLockLease> contend(CountDownLatch ready, CountDownLatch start,
                                                              String user, String owner) throws InterruptedException {
        ready.countDown();
        start.await();
        return repository.tryAcquire(user, owner, DistributedLockLease.Priority.NORMAL, Instant.now());
    }

    @Test
    void usersAreIndependentAndRestartCanStronglyVerifyThePersistedOwner() {
        Instant now = Instant.now();
        var first = repository.tryAcquire("user-a", "owner-a", DistributedLockLease.Priority.NORMAL, now).orElseThrow();
        var second = repository.tryAcquire("user-b", "owner-b", DistributedLockLease.Priority.NORMAL, now).orElseThrow();
        var restartedRepository = new DynamoDbDistributedLockRepository(client, tableName);

        assertTrue(restartedRepository.isCurrentOwner(first, now));
        assertTrue(restartedRepository.isCurrentOwner(second, now));
        assertTrue(repository.release(first));
        assertTrue(repository.release(second));
    }

    @Test
    void renewalAndReleaseRejectOldOwnersAndFencingTokenIncreasesOnTakeover() {
        Instant now = Instant.now();
        var oldLease = repository.tryAcquire("takeover-user", "old-owner",
                DistributedLockLease.Priority.NORMAL, now).orElseThrow();
        var renewedLease = repository.renew(oldLease, now.plusSeconds(20)).orElseThrow();

        Instant afterLease = renewedLease.expiresAt().plusMillis(1);
        var newLease = repository.tryAcquire("takeover-user", "new-owner",
                DistributedLockLease.Priority.NORMAL, afterLease).orElseThrow();

        assertTrue(newLease.fencingToken().compareTo(oldLease.fencingToken()) > 0);
        assertTrue(repository.renew(oldLease, afterLease).isEmpty());
        assertFalse(repository.release(oldLease));
        assertFalse(repository.isCurrentOwner(oldLease, afterLease));
        assertTrue(repository.release(newLease));
        assertFalse(repository.release(newLease));
    }

    @Test
    void recoveryWaitsForNormalOwnerThenFencesItAndBlocksNormalBypass() {
        Instant now = Instant.now();
        var normal = repository.tryAcquire("recovery-user", "normal-owner",
                DistributedLockLease.Priority.NORMAL, now).orElseThrow();
        Instant deadline = now.plusSeconds(30);
        assertTrue(repository.requestRecoveryPriority("recovery-user", "recovery-owner", deadline, now));
        assertTrue(repository.tryAcquire("recovery-user", "recovery-owner",
                DistributedLockLease.Priority.RECOVERY, now).isEmpty());
        assertTrue(repository.tryAcquire("recovery-user", "other-normal",
                DistributedLockLease.Priority.NORMAL, now).isEmpty());

        assertTrue(repository.release(normal));
        var recovery = repository.tryAcquire("recovery-user", "recovery-owner",
                DistributedLockLease.Priority.RECOVERY, now.plusMillis(1)).orElseThrow();
        assertTrue(recovery.fencingToken().compareTo(normal.fencingToken()) > 0);
        assertTrue(repository.renew(normal, now.plusMillis(2)).isEmpty());
        assertTrue(repository.isCurrentOwner(recovery, now.plusMillis(2)));
        assertTrue(repository.release(recovery));
    }
}
