package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.application.FixedOwnerUserIdProvider;
import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import com.projectalice.backend.security.infrastructure.EnvironmentFixedOwnerUserIdProvider;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {
    @Bean
    DynamoDbSecurityIdentityRepository securityIdentityRepository(DynamoDbClient client,
            AuditTableNames auditTables, Clock clock,
            @Value("${ALICE_SECURITY_DYNAMODB_TABLE_NAME:project-alice-security-local}") String table,
            @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String deviceTable) {
        return new DynamoDbSecurityIdentityRepository(client, table, deviceTable,
                new DynamoDbAuditActionFactory(client, auditTables), clock);
    }

    @Bean FixedOwnerUserIdProvider fixedOwnerUserIdProvider() { return new EnvironmentFixedOwnerUserIdProvider(); }

    @Bean HumanSessionService humanSessionService(DynamoDbSecurityIdentityRepository sessions,
            ObjectProvider<AllowedDeviceCredentialService> devices, FixedOwnerUserIdProvider ownerId) {
        return new HumanSessionService(sessions, devices, ownerId);
    }
}
