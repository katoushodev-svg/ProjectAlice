package com.projectalice.backend.backup.cleanup;

import com.projectalice.backend.recovery.application.DistributedLockService;
import com.projectalice.backend.operation.application.port.OperationRepository;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class ExportCleanupConfiguration {
    @Bean
    @ConditionalOnProperty(name = "ALICE_EXPORT_ARTIFACT_DIRECTORY")
    ExportArtifactStore exportArtifactStore(@Value("${ALICE_EXPORT_ARTIFACT_DIRECTORY}") String directory) {
        return new FileSystemExportArtifactStore(java.nio.file.Path.of(directory));
    }

    @Bean
    ExportCleanupRepository exportCleanupRepository(
            DynamoDbClient client,
            @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String memoryTable,
            @Value("${ALICE_EXPORT_CLEANUP_DYNAMODB_TABLE_NAME:project-alice-export-cleanup-local}") String cleanupTable) {
        return new DynamoDbExportCleanupRepository(client, memoryTable, cleanupTable);
    }

    @Bean
    ExportOperationTerminalizationService exportOperationTerminalizationService(
            OperationRepository operations, ExportCleanupRepository cleanup, Clock clock) {
        return new ExportOperationTerminalizationService(operations, cleanup, clock);
    }

    @Bean
    @ConditionalOnBean({ExportArtifactStore.class, ExportDekDestroyer.class})
    ExportCleanupWorker exportCleanupWorker(ExportCleanupRepository repository, ExportArtifactStore artifacts,
                                           ExportDekDestroyer deks, DistributedLockService locks, Clock clock) {
        return new ExportCleanupWorker(repository, artifacts, deks, locks, clock);
    }

    /** Starts recovery polling only when concrete, fail-closed artifact and DEK adapters are installed. */
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnBean(ExportCleanupWorker.class)
    ScheduledExecutorService exportCleanupRecoveryScheduler(ObjectProvider<ExportCleanupWorker> worker) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "alice-export-cleanup-recovery");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try { worker.getObject().runOnce(); }
            catch (RuntimeException failure) {
                System.getLogger(ExportCleanupConfiguration.class.getName()).log(
                        System.Logger.Level.WARNING, "Export cleanup sweep deferred; durable job remains pending");
            }
        }, 0, 30, TimeUnit.SECONDS);
        return scheduler;
    }
}
