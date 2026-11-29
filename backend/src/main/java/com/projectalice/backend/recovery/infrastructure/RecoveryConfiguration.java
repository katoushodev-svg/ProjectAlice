package com.projectalice.backend.recovery.infrastructure;

import com.projectalice.backend.recovery.application.DistributedLockService;
import com.projectalice.backend.recovery.application.port.out.DistributedLockRepository;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class RecoveryConfiguration {

    @Bean
    DistributedLockRepository distributedLockRepository(
            DynamoDbClient client,
            @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String table) {
        return new DynamoDbDistributedLockRepository(client, table);
    }

    @Bean(destroyMethod = "shutdown")
    ScheduledExecutorService distributedLockRenewalScheduler() {
        return Executors.newScheduledThreadPool(2, task -> {
            Thread thread = new Thread(task, "alice-distributed-lock-renewal");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    DistributedLockService distributedLockService(
            DistributedLockRepository repository, Clock clock, ScheduledExecutorService distributedLockRenewalScheduler) {
        return new DistributedLockService(repository, clock, distributedLockRenewalScheduler);
    }
}
