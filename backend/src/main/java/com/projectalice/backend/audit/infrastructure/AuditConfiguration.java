package com.projectalice.backend.audit.infrastructure;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.application.AuditOutboxWorker;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import java.net.URI;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.streams.DynamoDbStreamsClient;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.UUID;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** Runtime table configuration; table creation remains an infrastructure/setup boundary. */
@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {
    @Bean
    AuditTableNames auditTableNames(
            @Value("${ALICE_AUDIT_EVENT_DYNAMODB_TABLE_NAME:project-alice-audit-event-local}") String eventTableName,
            @Value("${ALICE_AUDIT_COORDINATION_DYNAMODB_TABLE_NAME:project-alice-audit-coordination-local}") String coordinationTableName) {
        return new AuditTableNames(eventTableName, coordinationTableName);
    }

    @Bean
    AuditRepository auditRepository(DynamoDbClient client, AuditTableNames tableNames) {
        return new DynamoDbAuditRepository(client, tableNames);
    }

    @Bean(destroyMethod = "close")
    AuditOutboxWorker auditOutboxWorker(AuditRepository repository, AuditTableNames tableNames) {
        if (!(repository instanceof DynamoDbAuditRepository dynamoRepository)) {
            throw new IllegalStateException("Audit worker requires DynamoDbAuditRepository");
        }
        return new AuditOutboxWorker(dynamoRepository, tableNames, UUID.randomUUID(), false);
    }

    @Bean(destroyMethod = "shutdown")
    ScheduledExecutorService auditOutboxPollingExecutor() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "audit-outbox-polling");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean
    AuditOutboxPollingScheduler auditOutboxPollingScheduler(AuditOutboxWorker worker, Clock clock,
            @Qualifier("auditOutboxPollingExecutor") ScheduledExecutorService auditOutboxPollingExecutor) {
        return new AuditOutboxPollingScheduler(worker, clock, auditOutboxPollingExecutor);
    }

    @Bean
    AuditOutboxStreamsConsumer auditOutboxStreamsConsumer(AuditOutboxWorker worker) {
        return new AuditOutboxStreamsConsumer(worker);
    }

    @Bean(destroyMethod = "close")
    DynamoDbStreamsClient auditDynamoDbStreamsClient(
            @Value("${ALICE_DYNAMODB_ENDPOINT:http://localhost:8000}") URI endpoint,
            @Value("${AWS_REGION:ap-northeast-1}") String region,
            @Value("${AWS_ACCESS_KEY_ID:local}") String accessKey,
            @Value("${AWS_SECRET_ACCESS_KEY:local}") String secretKey) {
        return DynamoDbStreamsClient.builder().endpointOverride(endpoint).region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)))
                .build();
    }

    @Bean
    AuditOutboxStreamsRuntime auditOutboxStreamsRuntime(DynamoDbClient dynamoDb,
            DynamoDbStreamsClient streams, AuditTableNames tableNames,
            AuditOutboxStreamsConsumer consumer, Clock clock,
            @Value("${ALICE_AUDIT_STREAMS_ENABLED:false}") boolean enabled) {
        return new AuditOutboxStreamsRuntime(dynamoDb, streams, tableNames.coordinationTableName(),
                consumer, clock, enabled);
    }
}
