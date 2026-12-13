package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.AllowedDeviceCredentialRepository;
import com.projectalice.backend.security.application.AllowedDeviceCredentialService.DeviceCredentialUnavailableException;
import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Implements the accepted DEVICE_CREDENTIAL# schema in the existing Memory Table. */
public final class DynamoDbAllowedDeviceCredentialRepository implements AllowedDeviceCredentialRepository {
    public static final int MAX_ACTIVE_DEVICES = 20;
    private static final String CONTROL_PK = "DEVICE_CREDENTIAL#CONTROL";
    private static final String CONTROL_SK = "STATE";
    private static final String DIRECTORY_PK = "DEVICE_CREDENTIAL#DIRECTORY#ACTIVE";
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 9, 9, true)
            .appendLiteral('Z').toFormatter(java.util.Locale.ROOT).withZone(ZoneOffset.UTC);

    private final DynamoDbClient client;
    private final String memoryTable;
    private final DynamoDbAuditActionFactory audit;
    private final Clock clock;
    private final String fixedOwnerUserId;

    public DynamoDbAllowedDeviceCredentialRepository(DynamoDbClient client, String memoryTable,
            DynamoDbAuditActionFactory audit, Clock clock, String fixedOwnerUserId) {
        this.client = Objects.requireNonNull(client);
        this.memoryTable = Objects.requireNonNull(memoryTable);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        if (memoryTable.isBlank()) throw new IllegalArgumentException("Memory table must not be blank");
        if (fixedOwnerUserId == null || !isCanonicalUuid(fixedOwnerUserId))
            throw new IllegalArgumentException("Fixed OWNER User ID must be a canonical UUID");
        this.fixedOwnerUserId = fixedOwnerUserId;
    }

    @Override public void ensureControlInitialized(Set<Integer> configuredKeyVersions) {
        Set<Integer> versions = checkedVersions(configuredKeyVersions);
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("pk", s(CONTROL_PK)); item.put("sk", s(CONTROL_SK));
        item.put("itemType", s("DEVICE_CREDENTIAL_CONTROL")); item.put("schemaVersion", n(1));
        item.put("activeCount", n(0)); item.put("maxActiveCount", n(MAX_ACTIVE_DEVICES));
        item.put("activeDigestKeyVersions", AttributeValue.builder().l(versions.stream().map(DynamoDbAllowedDeviceCredentialRepository::n).toList()).build());
        Map<String, AttributeValue> counts = new HashMap<>();
        versions.forEach(version -> counts.put(Integer.toString(version), n(0)));
        item.put("activeCountByKeyVersion", AttributeValue.builder().m(counts).build());
        item.put("version", n(1)); item.put("updatedAt", s(timestamp(clock.instant())));
        try {
            client.putItem(PutItemRequest.builder().tableName(memoryTable).item(item)
                    .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build());
        } catch (software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException exists) {
            // Another caller initialized the singleton; validate the winner below.
        } catch (RuntimeException failure) { throw unavailable(); }
        Control control = readControl();
        if (!control.keyVersions().containsAll(versions) || !versions.containsAll(control.keyVersions())) throw unavailable();
        validateControl(control);
    }

    @Override public Set<Integer> activeDigestKeyVersions() {
        Control control = readControl();
        validateControl(control);
        return control.keyVersions();
    }

    @Override public AllowedDeviceCredential issue(AllowedDeviceCredential device, String tokenDigest, int digestKeyVersion) {
        Objects.requireNonNull(device);
        validateDigest(tokenDigest);
        if (device.status() != AllowedDeviceCredential.Status.ACTIVE || device.credentialVersion().value() != 1)
            throw new IllegalArgumentException("Issue requires a new active device at version 1");
        for (int attempt = 0; attempt < 24; attempt++) {
            Control control = readControl();
            validateControl(control);
            if (control.activeCount() >= MAX_ACTIVE_DEVICES) throw new DeviceLimitReachedException();
            if (!control.keyVersions().contains(digestKeyVersion)) throw unavailable();
            Instant now = clock.instant();
            Map<String, AttributeValue> metadata = metadataItem(device.deviceId(), device.displayName(), tokenDigest,
                    digestKeyVersion, 1, now, null, null);
            Map<String, AttributeValue> locator = locatorItem(device.deviceId(), 1, digestKeyVersion, tokenDigest);
            Map<String, AttributeValue> directory = directoryItem(device.deviceId(), device.displayName(), now);
            List<TransactWriteItem> mutations = List.of(
                    put(metadata, "attribute_not_exists(pk) AND attribute_not_exists(sk)"),
                    put(locator, "attribute_not_exists(pk) AND attribute_not_exists(sk)"),
                    put(directory, "attribute_not_exists(pk) AND attribute_not_exists(sk)"),
                    updateControl(control, control.activeCount() + 1,
                            adjustCount(control, digestKeyVersion, 1), now));
            try {
                transact(mutations, "SECURITY_CREDENTIAL_REGISTERED",
                        payload(Map.of("credentialId", device.deviceId().value(), "occurredAt", timestamp(now))), now);
                return device;
            } catch (TransactionCanceledException conflict) {
                Control latest = readControl();
                if (latest.activeCount() >= MAX_ACTIVE_DEVICES) throw new DeviceLimitReachedException();
                if (findItem(deviceKey(device.deviceId())).isPresent()) throw new DeviceCredentialConflictException();
                pauseBeforeRetry(attempt);
            } catch (RuntimeException failure) { throw unavailable(); }
        }
        throw unavailable();
    }

    @Override public Optional<AllowedDeviceCredential> findActiveByTokenDigest(int digestKeyVersion, String tokenDigest) {
        validateDigest(tokenDigest);
        Map<String, AttributeValue> locator = get(locatorKey(digestKeyVersion, tokenDigest));
        if (locator.isEmpty()) return Optional.empty();
        if (!"DEVICE_CREDENTIAL_TOKEN_LOCATOR".equals(value(locator, "itemType"))) throw unavailable();
        if (!"ACTIVE".equals(value(locator, "statusHint"))) return Optional.empty();
        DeviceId deviceId;
        try { deviceId = new DeviceId(value(locator, "deviceId")); }
        catch (RuntimeException malformed) { throw unavailable(); }
        Map<String, AttributeValue> metadata = get(deviceKey(deviceId));
        if (metadata.isEmpty() || !"ACTIVE".equals(value(metadata, "status"))) return Optional.empty();
        String storedDigest = value(metadata, "tokenDigest");
        if (number(locator, "credentialVersion") != number(metadata, "credentialVersion")
                || number(locator, "digestKeyVersion") != number(metadata, "digestKeyVersion")
                || number(metadata, "digestKeyVersion") != digestKeyVersion
                || !deviceId.value().equals(value(metadata, "deviceId"))
                || !HmacSha256DeviceCredentialDigester.constantTimeEquals(storedDigest, tokenDigest)) return Optional.empty();
        return Optional.of(toDomain(metadata));
    }

    @Override public Optional<AllowedDeviceCredential> findByDeviceId(DeviceId deviceId) {
        Objects.requireNonNull(deviceId);
        Map<String, AttributeValue> item = findItem(deviceKey(deviceId)).orElse(Map.of());
        return item.isEmpty() ? Optional.empty() : Optional.of(toDomain(item));
    }

    @Override public List<AllowedDeviceCredential> listActive() {
        Control control = readControl();
        validateControl(control);
        List<AllowedDeviceCredential> devices = new ArrayList<>();
        Map<String, AttributeValue> start = null;
        do {
            var page = client.query(QueryRequest.builder().tableName(memoryTable)
                    .keyConditionExpression("pk = :pk AND begins_with(sk, :prefix)")
                    .expressionAttributeValues(Map.of(":pk", s(DIRECTORY_PK), ":prefix", s("DEVICE#")))
                    .consistentRead(true).exclusiveStartKey(start).build());
            for (Map<String, AttributeValue> entry : page.items()) {
                DeviceId id = new DeviceId(value(entry, "deviceId"));
                Map<String, AttributeValue> metadata = get(deviceKey(id));
                if (metadata.isEmpty() || !"ACTIVE".equals(value(metadata, "status"))) throw unavailable();
                devices.add(toDomain(metadata));
            }
            start = page.lastEvaluatedKey();
        } while (start != null && !start.isEmpty());
        if (devices.size() != control.activeCount() || devices.size() > MAX_ACTIVE_DEVICES) throw unavailable();
        devices.sort(Comparator.comparing(d -> d.deviceId().value()));
        return List.copyOf(devices);
    }

    @Override public AllowedDeviceCredential rotate(DeviceId deviceId, DeviceCredentialVersion expectedVersion,
            String tokenDigest, int digestKeyVersion) {
        validateDigest(tokenDigest);
        Map<String, AttributeValue> old = findItem(deviceKey(deviceId)).orElseThrow(DeviceCredentialNotFoundException::new);
        requireCurrent(old, expectedVersion);
        int oldKeyVersion = Math.toIntExact(number(old, "digestKeyVersion"));
        String oldDigest = value(old, "tokenDigest");
        Control control = readControl(); validateControl(control);
        if (!control.keyVersions().contains(digestKeyVersion)) throw unavailable();
        DeviceCredentialVersion next = expectedVersion.next();
        Instant now = clock.instant();
        List<TransactWriteItem> mutations = new ArrayList<>();
        mutations.add(put(locatorItem(deviceId, next.value(), digestKeyVersion, tokenDigest),
                "attribute_not_exists(pk) AND attribute_not_exists(sk)"));
        Update metadata = Update.builder().tableName(memoryTable).key(deviceKey(deviceId))
                .updateExpression("SET tokenDigest = :digest, digestKeyVersion = :keyVersion, credentialVersion = :nextVersion, rotatedAt = :now")
                .conditionExpression("#status = :active AND credentialVersion = :expected AND tokenDigest = :oldDigest AND digestKeyVersion = :oldKeyVersion")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(":digest", s(tokenDigest), ":keyVersion", n(digestKeyVersion),
                        ":nextVersion", n(next.value()), ":now", s(timestamp(now)), ":active", s("ACTIVE"),
                        ":expected", n(expectedVersion.value()), ":oldDigest", s(oldDigest), ":oldKeyVersion", n(oldKeyVersion))).build();
        mutations.add(TransactWriteItem.builder().update(metadata).build());
        mutations.add(TransactWriteItem.builder().delete(Delete.builder().tableName(memoryTable)
                .key(locatorKey(oldKeyVersion, oldDigest))
                .conditionExpression("deviceId = :id AND credentialVersion = :expected AND digestKeyVersion = :keyVersion")
                .expressionAttributeValues(Map.of(":id", s(deviceId.value()), ":expected", n(expectedVersion.value()),
                        ":keyVersion", n(oldKeyVersion))).build()).build());
        Map<String, Long> counts = adjustCount(control, oldKeyVersion, -1);
        counts = adjustCount(counts, digestKeyVersion, 1);
        mutations.add(updateControl(control, control.activeCount(), counts, now));
        try {
            transact(mutations, "SECURITY_CREDENTIAL_ROTATED",
                    payload(Map.of("credentialId", deviceId.value(), "occurredAt", timestamp(now))), now);
        } catch (TransactionCanceledException conflict) { throw new DeviceCredentialConflictException(); }
        return new AllowedDeviceCredential(deviceId, value(old, "displayName"), AllowedDeviceCredential.Status.ACTIVE,
                next, instant(old, "createdAt"), now, null);
    }

    @Override public void revoke(DeviceId deviceId, DeviceCredentialVersion expectedVersion, String reasonCode) {
        if (!Set.of("USER_REQUEST", "CREDENTIAL_REVOKED", "CREDENTIAL_REPLACED", "RECOVERY").contains(reasonCode))
            throw new IllegalArgumentException("Unsupported credential revoke reason");
        Map<String, AttributeValue> old = findItem(deviceKey(deviceId)).orElseThrow(DeviceCredentialNotFoundException::new);
        requireCurrent(old, expectedVersion);
        String oldDigest = value(old, "tokenDigest");
        int keyVersion = Math.toIntExact(number(old, "digestKeyVersion"));
        Control control = readControl(); validateControl(control);
        if (control.activeCount() < 1) throw unavailable();
        Instant now = clock.instant();
        Update metadata = Update.builder().tableName(memoryTable).key(deviceKey(deviceId))
                .updateExpression("SET #status = :revoked, revokedAt = :now REMOVE tokenDigest")
                .conditionExpression("#status = :active AND credentialVersion = :expected AND tokenDigest = :digest")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(":revoked", s("REVOKED"), ":now", s(timestamp(now)),
                        ":active", s("ACTIVE"), ":expected", n(expectedVersion.value()), ":digest", s(oldDigest))).build();
        List<TransactWriteItem> mutations = new ArrayList<>();
        mutations.add(TransactWriteItem.builder().update(metadata).build());
        mutations.add(TransactWriteItem.builder().delete(Delete.builder().tableName(memoryTable)
                .key(locatorKey(keyVersion, oldDigest))
                .conditionExpression("deviceId = :id AND credentialVersion = :expected AND digestKeyVersion = :keyVersion")
                .expressionAttributeValues(Map.of(":id", s(deviceId.value()), ":expected", n(expectedVersion.value()),
                        ":keyVersion", n(keyVersion))).build()).build());
        mutations.add(TransactWriteItem.builder().delete(Delete.builder().tableName(memoryTable)
                .key(directoryKey(deviceId)).conditionExpression("deviceId = :id")
                .expressionAttributeValues(Map.of(":id", s(deviceId.value()))).build()).build());
        mutations.add(updateControl(control, control.activeCount() - 1, adjustCount(control, keyVersion, -1), now));
        try {
            transact(mutations, "SECURITY_CREDENTIAL_REVOKED",
                    payload(Map.of("credentialId", deviceId.value(), "reasonCode", reasonCode,
                            "occurredAt", timestamp(now))), now);
        } catch (TransactionCanceledException conflict) { throw new DeviceCredentialConflictException(); }
    }

    private void transact(List<TransactWriteItem> mutations, String eventType, String payload, Instant now) {
        try {
            var audited = audit.securityTransaction(AuditScope.USER, fixedOwnerUserId, eventType, payload, now, mutations);
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(audited.actions()).build());
        } catch (TransactionCanceledException conflict) { throw conflict; }
        catch (RuntimeException failure) { throw unavailable(); }
    }

    private TransactWriteItem updateControl(Control before, long nextCount, Map<String, Long> counts, Instant now) {
        Map<String, AttributeValue> countValues = new HashMap<>();
        counts.forEach((version, count) -> countValues.put(version, n(count)));
        Update update = Update.builder().tableName(memoryTable).key(controlKey())
                .updateExpression("SET activeCount = :count, #version = :nextVersion, updatedAt = :now, activeCountByKeyVersion = :counts")
                .conditionExpression("#version = :expectedVersion AND activeCount = :expectedCount AND maxActiveCount = :maxCount")
                .expressionAttributeNames(Map.of("#version", "version"))
                .expressionAttributeValues(Map.of(":count", n(nextCount), ":nextVersion", n(before.version() + 1),
                        ":now", s(timestamp(now)), ":counts", AttributeValue.builder().m(countValues).build(),
                        ":expectedVersion", n(before.version()), ":expectedCount", n(before.activeCount()),
                        ":maxCount", n(MAX_ACTIVE_DEVICES))).build();
        return TransactWriteItem.builder().update(update).build();
    }

    private Control readControl() {
        Map<String, AttributeValue> item = get(controlKey());
        if (item.isEmpty() || !"DEVICE_CREDENTIAL_CONTROL".equals(value(item, "itemType"))
                || number(item, "schemaVersion") != 1) throw unavailable();
        Set<Integer> versions = new TreeSet<>();
        var listed = item.get("activeDigestKeyVersions");
        if (listed == null || listed.l() == null) throw unavailable();
        try {
            for (AttributeValue value : listed.l()) {
                int version = Integer.parseInt(value.n());
                if (version < 1 || !versions.add(version)) throw unavailable();
            }
        }
        catch (RuntimeException malformed) { throw unavailable(); }
        Map<String, Long> counts = new HashMap<>();
        var map = item.get("activeCountByKeyVersion");
        if (map == null || map.m() == null) throw unavailable();
        try { map.m().forEach((key, value) -> counts.put(key, Long.parseLong(value.n()))); }
        catch (RuntimeException malformed) { throw unavailable(); }
        return new Control(Math.toIntExact(number(item, "activeCount")), Math.toIntExact(number(item, "maxActiveCount")),
                Math.toIntExact(number(item, "version")), Set.copyOf(versions), Map.copyOf(counts));
    }

    private static void validateControl(Control control) {
        if (control.activeCount() < 0 || control.activeCount() > MAX_ACTIVE_DEVICES
                || control.maxActiveCount() != MAX_ACTIVE_DEVICES || control.version() < 1
                || control.keyVersions().isEmpty() || control.keyVersions().size() > 2
                || !control.counts().keySet().equals(control.keyVersions().stream()
                        .map(version -> Integer.toString(version)).collect(java.util.stream.Collectors.toSet()))) throw unavailable();
        long total = 0;
        for (int version : control.keyVersions()) {
            Long count = control.counts().get(Integer.toString(version));
            if (count == null || count < 0 || count > MAX_ACTIVE_DEVICES) throw unavailable();
            total += count;
        }
        if (total != control.activeCount()) throw unavailable();
    }

    private static Map<String, Long> adjustCount(Control control, int version, long delta) {
        return adjustCount(control.counts(), version, delta);
    }

    private static Map<String, Long> adjustCount(Map<String, Long> current, int version, long delta) {
        Map<String, Long> updated = new HashMap<>(current);
        Long old = updated.get(Integer.toString(version));
        if (old == null || old + delta < 0) throw unavailable();
        updated.put(Integer.toString(version), old + delta);
        return Map.copyOf(updated);
    }

    private static Map<String, AttributeValue> metadataItem(DeviceId id, String displayName, String digest,
            int keyVersion, int credentialVersion, Instant createdAt, Instant rotatedAt, Instant revokedAt) {
        Map<String, AttributeValue> item = new HashMap<>(deviceKey(id));
        item.put("itemType", s("ALLOWED_DEVICE_CREDENTIAL")); item.put("schemaVersion", n(1));
        item.put("deviceId", s(id.value())); item.put("displayName", s(displayName)); item.put("status", s("ACTIVE"));
        item.put("tokenDigest", s(digest)); item.put("digestKeyVersion", n(keyVersion));
        item.put("credentialVersion", n(credentialVersion)); item.put("createdAt", s(timestamp(createdAt)));
        if (rotatedAt != null) item.put("rotatedAt", s(timestamp(rotatedAt)));
        if (revokedAt != null) item.put("revokedAt", s(timestamp(revokedAt)));
        return item;
    }

    private static Map<String, AttributeValue> locatorItem(DeviceId id, int credentialVersion, int keyVersion, String digest) {
        Map<String, AttributeValue> item = new HashMap<>(locatorKey(keyVersion, digest));
        item.put("itemType", s("DEVICE_CREDENTIAL_TOKEN_LOCATOR")); item.put("deviceId", s(id.value()));
        item.put("credentialVersion", n(credentialVersion)); item.put("digestKeyVersion", n(keyVersion));
        item.put("statusHint", s("ACTIVE"));
        return item;
    }

    private static Map<String, AttributeValue> directoryItem(DeviceId id, String displayName, Instant createdAt) {
        Map<String, AttributeValue> item = new HashMap<>(directoryKey(id));
        item.put("itemType", s("DEVICE_CREDENTIAL_ACTIVE_DIRECTORY")); item.put("deviceId", s(id.value()));
        item.put("displayName", s(displayName)); item.put("createdAt", s(timestamp(createdAt)));
        return item;
    }

    private static Map<String, AttributeValue> deviceKey(DeviceId id) { return key("DEVICE_CREDENTIAL#ID#" + id.value(), "META"); }
    private static Map<String, AttributeValue> locatorKey(int version, String digest) {
        return key("DEVICE_CREDENTIAL#TOKEN#" + version + "#" + digest, "ACTIVE");
    }
    private static Map<String, AttributeValue> directoryKey(DeviceId id) { return key(DIRECTORY_PK, "DEVICE#" + id.value()); }
    private static Map<String, AttributeValue> controlKey() { return key(CONTROL_PK, CONTROL_SK); }
    private Map<String, AttributeValue> get(Map<String, AttributeValue> key) {
        try { return client.getItem(GetItemRequest.builder().tableName(memoryTable).key(key).consistentRead(true).build()).item(); }
        catch (RuntimeException failure) { throw unavailable(); }
    }
    private Optional<Map<String, AttributeValue>> findItem(Map<String, AttributeValue> key) {
        Map<String, AttributeValue> item = get(key);
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(item);
    }
    private TransactWriteItem put(Map<String, AttributeValue> item, String condition) {
        return TransactWriteItem.builder().put(Put.builder().tableName(memoryTable).item(item).conditionExpression(condition).build()).build();
    }
    private static AllowedDeviceCredential toDomain(Map<String, AttributeValue> item) {
        try {
            if (!"ALLOWED_DEVICE_CREDENTIAL".equals(value(item, "itemType")) || number(item, "schemaVersion") != 1)
                throw unavailable();
            DeviceId id = new DeviceId(value(item, "deviceId"));
            AllowedDeviceCredential.Status status = AllowedDeviceCredential.Status.valueOf(value(item, "status"));
            if (status == AllowedDeviceCredential.Status.ACTIVE) {
                validateDigest(value(item, "tokenDigest"));
                if (number(item, "digestKeyVersion") < 1) throw unavailable();
            } else if (item.containsKey("tokenDigest")) throw unavailable();
            return new AllowedDeviceCredential(id, value(item, "displayName"), status,
                    new DeviceCredentialVersion(Math.toIntExact(number(item, "credentialVersion"))),
                    instant(item, "createdAt"), optionalInstant(item, "rotatedAt"), optionalInstant(item, "revokedAt"));
        } catch (RuntimeException malformed) { throw unavailable(); }
    }
    private static void requireCurrent(Map<String, AttributeValue> item, DeviceCredentialVersion expected) {
        if (!"ACTIVE".equals(value(item, "status")) || !item.containsKey("tokenDigest")
                || number(item, "credentialVersion") != expected.value()) throw new DeviceCredentialConflictException();
    }
    private static Set<Integer> checkedVersions(Set<Integer> versions) {
        if (versions == null || versions.isEmpty() || versions.size() > 2
                || versions.stream().anyMatch(v -> v == null || v < 1)) throw unavailable();
        return Set.copyOf(new TreeSet<>(versions));
    }
    private static void validateDigest(String digest) {
        if (digest == null || !digest.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException("Invalid credential digest");
    }
    private static String payload(Map<String, String> fields) {
        // Payload property order is immaterial to the canonical Audit hash, and values are closed/bounded.
        return fields.entrySet().stream().map(e -> quote(e.getKey()) + ":" + quote(e.getValue()))
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }
    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    private static String timestamp(Instant value) { return TIMESTAMP.format(value); }
    private static Instant instant(Map<String, AttributeValue> item, String field) { return Instant.parse(value(item, field)); }
    private static Instant optionalInstant(Map<String, AttributeValue> item, String field) {
        return item.containsKey(field) ? Instant.parse(value(item, field)) : null;
    }
    private static String value(Map<String, AttributeValue> item, String field) {
        AttributeValue value = item == null ? null : item.get(field);
        if (value == null || value.s() == null) throw unavailable();
        return value.s();
    }
    private static long number(Map<String, AttributeValue> item, String field) {
        try { return Long.parseLong(item.get(field).n()); }
        catch (RuntimeException malformed) { throw unavailable(); }
    }
    private static Map<String, AttributeValue> key(String pk, String sk) { return Map.of("pk", s(pk), "sk", s(sk)); }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
    private static boolean isCanonicalUuid(String value) {
        try { return UUID.fromString(value).toString().equals(value); }
        catch (RuntimeException invalid) { return false; }
    }
    private static DeviceCredentialUnavailableException unavailable() { return new DeviceCredentialUnavailableException(); }
    private static void pauseBeforeRetry(int attempt) {
        try { Thread.sleep(Math.min(1L << Math.min(attempt, 5), 25L)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw unavailable(); }
    }

    private record Control(int activeCount, int maxActiveCount, int version,
            Set<Integer> keyVersions, Map<String, Long> counts) {}

    public static final class DeviceLimitReachedException extends RuntimeException {
        public DeviceLimitReachedException() { super("Maximum active device count reached"); }
    }
    public static final class DeviceCredentialConflictException extends RuntimeException {
        public DeviceCredentialConflictException() { super("Device credential state changed concurrently"); }
    }
    private static final class DeviceCredentialNotFoundException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private DeviceCredentialNotFoundException() { super("Active device credential not found"); }
    }
}
