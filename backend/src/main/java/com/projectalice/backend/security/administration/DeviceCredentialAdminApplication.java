package com.projectalice.backend.security.administration;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.infrastructure.DynamoDbAllowedDeviceCredentialRepository;
import com.projectalice.backend.security.infrastructure.EnvironmentDeviceCredentialDigestKeyProvider;
import com.projectalice.backend.security.infrastructure.HmacSha256DeviceCredentialDigester;
import java.io.PrintWriter;
import java.net.URI;
import java.time.Clock;
import java.util.Map;
import java.util.Scanner;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Entrypoint dispatched by ProjectAliceApplication for a local, non-HTTP administration process. */
public final class DeviceCredentialAdminApplication {
    private DeviceCredentialAdminApplication() {}

    public static int run(String[] args) {
        Map<String, String> env = System.getenv();
        URI endpoint = URI.create(env.getOrDefault("ALICE_DYNAMODB_ENDPOINT", "http://localhost:8000"));
        String host = endpoint.getHost();
        if (host == null || !(host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1"))) {
            throw new IllegalArgumentException("Local administration requires the configured loopback DynamoDB endpoint");
        }
        String ownerId = required(env, "ALICE_FIXED_OWNER_USER_ID");
        String accessKey = env.getOrDefault("AWS_ACCESS_KEY_ID", "local");
        String secretKey = env.getOrDefault("AWS_SECRET_ACCESS_KEY", "local");
        String region = env.getOrDefault("AWS_REGION", "ap-northeast-1");
        String memoryTable = env.getOrDefault("ALICE_MEMORY_DYNAMODB_TABLE_NAME", "project-alice-memory-local");
        AuditTableNames auditTables = new AuditTableNames(
                env.getOrDefault("ALICE_AUDIT_EVENT_DYNAMODB_TABLE_NAME", "project-alice-audit-event-local"),
                env.getOrDefault("ALICE_AUDIT_COORDINATION_DYNAMODB_TABLE_NAME", "project-alice-audit-coordination-local"));
        EnvironmentDeviceCredentialDigestKeyProvider keys = new EnvironmentDeviceCredentialDigestKeyProvider(env);
        try (DynamoDbClient client = DynamoDbClient.builder().endpointOverride(endpoint).region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey))).build()) {
            var repository = new DynamoDbAllowedDeviceCredentialRepository(client, memoryTable,
                    new DynamoDbAuditActionFactory(client, auditTables), Clock.systemUTC(), ownerId);
            var service = new AllowedDeviceCredentialService(repository, keys,
                    new HmacSha256DeviceCredentialDigester(keys), Clock.systemUTC());
            var command = new DeviceCredentialAdminCommand(new DeviceCredentialLocalAdministration(service));
            return command.run(args, new Scanner(System.in), new PrintWriter(System.out, true),
                    new PrintWriter(System.err, true));
        }
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Required local configuration is missing: " + name);
        return value;
    }
}
