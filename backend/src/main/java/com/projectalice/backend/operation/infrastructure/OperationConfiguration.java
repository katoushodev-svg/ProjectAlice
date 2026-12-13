package com.projectalice.backend.operation.infrastructure;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.infrastructure.persistence.dynamodb.DynamoDbOperationRepository;
import com.projectalice.backend.operation.application.OperationIntakeService;
import com.projectalice.backend.operation.infrastructure.idempotency.EnvironmentGenericOperationDigestSecretProvider;
import com.projectalice.backend.recovery.application.DistributedLockService;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class OperationConfiguration {
    @Bean EnvironmentGenericOperationDigestSecretProvider genericOperationDigestSecretProvider() {
        return new EnvironmentGenericOperationDigestSecretProvider();
    }

    @Bean OperationIntakeService operationIntakeService(OperationRepository operations, DistributedLockService locks,
            EnvironmentGenericOperationDigestSecretProvider secrets) {
        return new OperationIntakeService(operations, locks, secrets, Clock.systemUTC());
    }

    @Bean
    OperationRepository operationRepository(DynamoDbClient client,
                                           @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String tableName,
                                           AuditTableNames auditTableNames) {
        DynamoDbAuditActionFactory factory = new DynamoDbAuditActionFactory(client, auditTableNames);
        return new DynamoDbOperationRepository(client, tableName, factory);
    }
}
