package com.projectalice.backend.operation.infrastructure;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.infrastructure.persistence.dynamodb.DynamoDbOperationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class OperationConfiguration {
    @Bean
    OperationRepository operationRepository(DynamoDbClient client,
                                           @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String tableName,
                                           AuditTableNames auditTableNames) {
        DynamoDbAuditActionFactory factory = new DynamoDbAuditActionFactory(client, auditTableNames);
        return new DynamoDbOperationRepository(client, tableName, factory);
    }
}
