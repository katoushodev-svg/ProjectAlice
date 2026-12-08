package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.AllowedDeviceCredentialRepository;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.application.DeviceCredentialDigestKeyProvider;
import com.projectalice.backend.security.application.DeviceCredentialDigester;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Configuration(proxyBeanMethods = false)
public class DeviceCredentialConfiguration {
    @Bean
    @ConditionalOnProperty(name = "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION")
    DeviceCredentialDigestKeyProvider deviceCredentialDigestKeyProvider() {
        return new EnvironmentDeviceCredentialDigestKeyProvider();
    }

    @Bean
    @ConditionalOnBean(DeviceCredentialDigestKeyProvider.class)
    DeviceCredentialDigester deviceCredentialDigester(DeviceCredentialDigestKeyProvider keys) {
        return new HmacSha256DeviceCredentialDigester(keys);
    }

    @Bean
    @ConditionalOnBean(DeviceCredentialDigestKeyProvider.class)
    @ConditionalOnProperty(name = "ALICE_FIXED_OWNER_USER_ID")
    AllowedDeviceCredentialRepository allowedDeviceCredentialRepository(DynamoDbClient client,
            AuditTableNames auditTables, Clock clock,
            DeviceCredentialDigestKeyProvider keys,
            @Value("${ALICE_MEMORY_DYNAMODB_TABLE_NAME:project-alice-memory-local}") String memoryTable,
            @Value("${ALICE_FIXED_OWNER_USER_ID}") String fixedOwnerUserId) {
        // Validate key state at construction so configured-but-invalid credentials fail closed.
        keys.configuredKeyVersions();
        return new DynamoDbAllowedDeviceCredentialRepository(client, memoryTable,
                new DynamoDbAuditActionFactory(client, auditTables), clock, fixedOwnerUserId);
    }

    @Bean
    @ConditionalOnBean({AllowedDeviceCredentialRepository.class, DeviceCredentialDigestKeyProvider.class, DeviceCredentialDigester.class})
    AllowedDeviceCredentialService allowedDeviceCredentialService(AllowedDeviceCredentialRepository repository,
            DeviceCredentialDigestKeyProvider keys, DeviceCredentialDigester digester, Clock clock) {
        return new AllowedDeviceCredentialService(repository, keys, digester, clock);
    }
}
