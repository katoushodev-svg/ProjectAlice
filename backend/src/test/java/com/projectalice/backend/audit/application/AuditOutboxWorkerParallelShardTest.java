package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.port.AuditRepository.OutboxPage;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AuditOutboxWorkerParallelShardTest {
    @Test
    void processesEightShardsWithAtMostFourConcurrentQueries() throws Exception {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger queries = new AtomicInteger();
        CountDownLatch firstFourEntered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        when(repository.pageOutboxShard(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.eq(100),
                org.mockito.ArgumentMatchers.isNull())).thenAnswer(invocation -> {
                    queries.incrementAndGet();
                    int running = active.incrementAndGet();
                    maximum.accumulateAndGet(running, Math::max);
                    firstFourEntered.countDown();
                    if (firstFourEntered.getCount() == 0) release.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    active.decrementAndGet();
                    return new OutboxPage(List.of(), null);
                });
        UUID id = UUID.randomUUID();
        try (var worker = new AuditOutboxWorker(repository, new AuditTableNames("events", "coordination"), id, false)) {
            assertEquals(0, worker.processAllShards(id.toString(), Instant.EPOCH.toEpochMilli()));
        }
        assertEquals(8, queries.get());
        assertEquals(4, maximum.get());
    }
}
