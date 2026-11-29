package com.projectalice.backend.audit.infrastructure;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
}
