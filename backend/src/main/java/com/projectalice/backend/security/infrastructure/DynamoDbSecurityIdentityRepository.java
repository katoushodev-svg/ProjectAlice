package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedHumanSession;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Persists fixed-OWNER Human Sessions bound to an active Allowed Device Credential. */
public final class DynamoDbSecurityIdentityRepository {
    public static final Duration SESSION_TTL = Duration.ofHours(12);
    public static final int SESSION_SLOT_COUNT = 5;
    private final DynamoDbClient client;
    private final String table;
    private final String deviceTable;
    private final DynamoDbAuditActionFactory audit;
    private final Clock clock;
    private final SecureRandom random;

    public DynamoDbSecurityIdentityRepository(DynamoDbClient client, String table,
            DynamoDbAuditActionFactory audit, Clock clock) {
        this(client, table, "project-alice-memory-local", audit, clock, new SecureRandom());
    }

    public DynamoDbSecurityIdentityRepository(DynamoDbClient client, String table, String deviceTable,
            DynamoDbAuditActionFactory audit, Clock clock) {
        this(client, table, deviceTable, audit, clock, new SecureRandom());
    }

    DynamoDbSecurityIdentityRepository(DynamoDbClient client, String table, String deviceTable,
            DynamoDbAuditActionFactory audit, Clock clock, SecureRandom random) {
        this.client = Objects.requireNonNull(client);
        this.table = Objects.requireNonNull(table);
        this.deviceTable = Objects.requireNonNull(deviceTable);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.random = Objects.requireNonNull(random);
        if (table.isBlank() || deviceTable.isBlank()) throw new IllegalArgumentException("Security and device tables must not be blank");
    }

    /** Issues an opaque Session for a verified device and the configured fixed OWNER. */
    public IssuedHumanSession issueSession(String fixedOwnerUserId, DeviceId deviceId,
            DeviceCredentialVersion credentialVersion) {
        requireUuid(fixedOwnerUserId);
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(credentialVersion, "credentialVersion");
        for (int attempt = 0; attempt < SESSION_SLOT_COUNT; attempt++) {
            try { return issueSessionAttempt(fixedOwnerUserId, deviceId, credentialVersion); }
            catch (RetryableIssueConflict conflict) {
                if (attempt + 1 == SESSION_SLOT_COUNT)
                    throw new SecurityAuthorityException("Session issuance contention exceeded retry bound", conflict);
            }
        }
        throw new SecurityAuthorityException("Session issuance failed");
    }

    private IssuedHumanSession issueSessionAttempt(String userId, DeviceId deviceId,
            DeviceCredentialVersion credentialVersion) {
        String credentialId = deviceId.value();
        Instant now = clock.instant(); Instant expires = now.plus(SESSION_TTL);
        String sessionId = UUID.randomUUID().toString();
        byte[] tokenBytes = new byte[32]; random.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        byte[] tokenHash = sha256(token.getBytes(StandardCharsets.US_ASCII));
        String tokenHex = HexFormat.of().formatHex(tokenHash);

        List<Map<String, AttributeValue>> slots = new ArrayList<>();
        for (int i = 0; i < SESSION_SLOT_COUNT; i++) {
            Map<String, AttributeValue> existing = client.getItem(GetItemRequest.builder().tableName(table)
                    .key(key("USER#" + userId, slotSk(i))).consistentRead(true).build()).item();
            slots.add(existing == null ? Map.of() : existing);
        }
        int selected = -1;
        for (int i = 0; i < slots.size(); i++) {
            Map<String, AttributeValue> slot = slots.get(i);
            if (slot.isEmpty() || (slot.get("expiresAt") != null && slot.get("expiresAt").n() != null
                    && number(slot, "expiresAt") <= now.getEpochSecond())) { selected = i; break; }
        }
        if (selected < 0) throw new SessionLimitReachedException();

        Map<String, AttributeValue> session = item("USER#" + userId, "SESSION#" + sessionId, "HUMAN_SESSION");
        session.put("sessionId", s(sessionId)); session.put("tokenHash", binary(tokenHash));
        session.put("credentialId", s(credentialId)); session.put("deviceId", s(credentialId));
        session.put("credentialVersion", n(credentialVersion.value())); session.put("status", s("ACTIVE"));
        session.put("issuedAt", n(now.getEpochSecond())); session.put("expiresAt", n(expires.getEpochSecond()));
        session.put("ttl", n(expires.getEpochSecond()));
        Map<String, AttributeValue> locator = item("SESSION_TOKEN#" + tokenHex, "LOCATOR", "SESSION_TOKEN_LOCATOR");
        locator.put("userId", s(userId)); locator.put("sessionId", s(sessionId));
        locator.put("ttl", n(expires.getEpochSecond()));
        Map<String, AttributeValue> slot = item("USER#" + userId, slotSk(selected), "SESSION_SLOT");
        slot.put("sessionId", s(sessionId)); slot.put("expiresAt", n(expires.getEpochSecond()));
        slot.put("ttl", n(expires.getEpochSecond()));

        List<TransactWriteItem> mutations = new ArrayList<>();
        mutations.add(TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName(deviceTable)
                .key(key("DEVICE_CREDENTIAL#ID#" + deviceId.value(), "META"))
                .conditionExpression("deviceId = :deviceId AND #status = :active AND credentialVersion = :version")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(":deviceId", s(deviceId.value()), ":active", s("ACTIVE"),
                        ":version", n(credentialVersion.value()))).build()).build());
        Map<String, AttributeValue> oldSlot = slots.get(selected);
        Put.Builder slotPut = Put.builder().tableName(table).item(slot);
        if (oldSlot.isEmpty()) slotPut.conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)");
        else slotPut.conditionExpression("expiresAt <= :now").expressionAttributeValues(Map.of(":now", n(now.getEpochSecond())));
        mutations.add(TransactWriteItem.builder().put(slotPut.build()).build());
        mutations.add(TransactWriteItem.builder().put(Put.builder().tableName(table).item(session)
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build());
        mutations.add(TransactWriteItem.builder().put(Put.builder().tableName(table).item(locator)
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build());
        String payload = payload(Map.of("sessionId", sessionId, "credentialId", credentialId, "occurredAt", timestamp(now)));
        var audited = audit.securityTransaction(AuditScope.USER, userId, "SECURITY_SESSION_ISSUED", payload, now, mutations);
        try { client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(audited.actions()).build()); }
        catch (TransactionCanceledException failure) {
            if (retryableIssueConflict(failure)) throw new RetryableIssueConflict(failure);
            throw new SecurityAuthorityException("Could not issue Session", failure);
        }
        catch (RuntimeException failure) { throw new SecurityAuthorityException("Could not issue Session", failure); }
        return new IssuedHumanSession(sessionId, token, expires);
    }

    /** Resolves identity only from a valid opaque token; never accepts a client-supplied user ID. */
    public AuthenticatedOwner authenticate(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        byte[] tokenBytes;
        try { tokenBytes = Base64.getUrlDecoder().decode(token); } catch (IllegalArgumentException invalid) { return null; }
        if (tokenBytes.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes).equals(token)) return null;
        byte[] hash = sha256(token.getBytes(StandardCharsets.US_ASCII));
        String locatorPk = "SESSION_TOKEN#" + HexFormat.of().formatHex(hash);
        Map<String, AttributeValue> locator;
        try { locator = client.getItem(GetItemRequest.builder().tableName(table).key(key(locatorPk, "LOCATOR")).consistentRead(true).build()).item(); }
        catch (RuntimeException failure) { throw new SecurityAuthorityException("Could not validate Session", failure); }
        if (locator == null || locator.isEmpty()) return null;
        String userId = str(locator, "userId"), sessionId = str(locator, "sessionId");
        if (!isUuid(userId) || sessionId == null) return null;
        Map<String, AttributeValue> session;
        try { session = client.getItem(GetItemRequest.builder().tableName(table)
                .key(key("USER#" + userId, "SESSION#" + sessionId)).consistentRead(true).build()).item(); }
        catch (RuntimeException failure) { throw new SecurityAuthorityException("Could not validate Session", failure); }
        if (session == null || session.isEmpty() || session.get("tokenHash") == null
                || !"ACTIVE".equals(str(session, "status"))
                || number(session, "expiresAt") <= clock.instant().getEpochSecond()
                || !MessageDigest.isEqual(hash, session.get("tokenHash").b().asByteArray())) return null;
        String deviceId = str(session, "deviceId");
        long credentialVersion = number(session, "credentialVersion");
        if (!isUuid(deviceId) || credentialVersion < 1 || !deviceId.equals(str(session, "credentialId"))) return null;
        Map<String, AttributeValue> device;
        try { device = client.getItem(GetItemRequest.builder().tableName(deviceTable)
                .key(key("DEVICE_CREDENTIAL#ID#" + deviceId, "META")).consistentRead(true).build()).item(); }
        catch (RuntimeException failure) { throw new SecurityAuthorityException("Could not validate Session", failure); }
        if (device == null || device.isEmpty() || !"ACTIVE".equals(str(device, "status"))
                || !deviceId.equals(str(device, "deviceId"))
                || number(device, "credentialVersion") != credentialVersion) return null;
        return new AuthenticatedOwner(userId, sessionId, str(session, "credentialId"), deviceId, credentialVersion);
    }

    public void revokeSession(AuthenticatedOwner owner, String reasonCode) {
        Objects.requireNonNull(owner); requireReason(reasonCode);
        Instant now = clock.instant();
        Map<String, AttributeValue> key = key("USER#" + owner.userId(), "SESSION#" + owner.sessionId());
        Map<String, AttributeValue> session = client.getItem(GetItemRequest.builder().tableName(table).key(key).consistentRead(true).build()).item();
        if (session == null || session.isEmpty() || !"ACTIVE".equals(str(session, "status"))) return;
        String tokenHashHex = HexFormat.of().formatHex(session.get("tokenHash").b().asByteArray());
        List<TransactWriteItem> mutations = revokeMutations(owner.userId(), owner.sessionId(), tokenHashHex, now);
        var audited = audit.securityTransaction(AuditScope.USER, owner.userId(), "SECURITY_SESSION_REVOKED",
                payload(Map.of("sessionId", owner.sessionId(), "reasonCode", reasonCode, "occurredAt", timestamp(now))), now, mutations);
        transact(audited.actions(), "Could not revoke Session");
    }

    private List<TransactWriteItem> revokeMutations(String userId, String sessionId, String tokenHashHex, Instant now) {
        Map<String, AttributeValue> sessionKey = key("USER#" + userId, "SESSION#" + sessionId);
        Update sessionUpdate = Update.builder().tableName(table).key(sessionKey)
                .updateExpression("SET #status = :revoked, revokedAt = :now")
                .conditionExpression("sessionId = :sid AND #status = :active")
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(Map.of(":sid", s(sessionId), ":active", s("ACTIVE"), ":revoked", s("REVOKED"), ":now", n(now.getEpochSecond()))).build();
        List<TransactWriteItem> actions = new ArrayList<>(); actions.add(TransactWriteItem.builder().update(sessionUpdate).build());
        actions.add(TransactWriteItem.builder().delete(Delete.builder().tableName(table)
                .key(key("SESSION_TOKEN#" + tokenHashHex, "LOCATOR"))
                .conditionExpression("userId = :uid AND sessionId = :sid")
                .expressionAttributeValues(Map.of(":uid", s(userId), ":sid", s(sessionId))).build()).build());
        int slotNumber = findSlot(userId, sessionId);
        if (slotNumber >= 0) actions.add(TransactWriteItem.builder().delete(Delete.builder().tableName(table)
                .key(key("USER#" + userId, slotSk(slotNumber)))
                .conditionExpression("attribute_not_exists(pk) OR sessionId = :sid")
                .expressionAttributeValues(Map.of(":sid", s(sessionId))).build()).build());
        return actions;
    }

    private int findSlot(String userId, String sessionId) {
        for (int i = 0; i < SESSION_SLOT_COUNT; i++) {
            Map<String, AttributeValue> slot = client.getItem(GetItemRequest.builder().tableName(table)
                    .key(key("USER#" + userId, slotSk(i))).consistentRead(true).build()).item();
            if (slot != null && sessionId.equals(str(slot, "sessionId"))) return i;
        }
        return -1;
    }

    private void transact(List<TransactWriteItem> actions, String message) {
        try { client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build()); }
        catch (RuntimeException failure) { throw new SecurityAuthorityException(message, failure); }
    }

    private static boolean retryableIssueConflict(TransactionCanceledException failure) {
        List<CancellationReason> reasons = failure.cancellationReasons();
        if (reasons == null || reasons.size() != 7) return false;
        boolean expectedConflict = false;
        for (int i = 0; i < reasons.size(); i++) {
            String code = reasons.get(i).code();
            if (code == null || code.equals("None")) continue;
            if ((i == 1 || i == 4) && (code.equals("ConditionalCheckFailed") || code.equals("TransactionConflict"))) {
                expectedConflict = true;
                continue;
            }
            return false;
        }
        return expectedConflict;
    }

    private static Map<String, AttributeValue> item(String pk, String sk, String type) {
        return new java.util.HashMap<>(Map.of("pk", s(pk), "sk", s(sk), "itemType", s(type)));
    }
    private static Map<String, AttributeValue> key(String pk, String sk) { return Map.of("pk", s(pk), "sk", s(sk)); }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
    private static AttributeValue binary(byte[] value) { return AttributeValue.builder().b(SdkBytes.fromByteArray(value)).build(); }
    private static String str(Map<String, AttributeValue> item, String field) { return item.containsKey(field) ? item.get(field).s() : null; }
    private static long number(Map<String, AttributeValue> item, String field) { try { return Long.parseLong(item.get(field).n()); } catch (RuntimeException e) { return 0; } }
    private static String slotSk(int n) { return "SESSION_SLOT#" + String.format(java.util.Locale.ROOT, "%02d", n); }
    private static byte[] sha256(byte[] input) { try { return MessageDigest.getInstance("SHA-256").digest(input); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static String timestamp(Instant i) { return new java.time.format.DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd'T'HH:mm:ss").appendFraction(java.time.temporal.ChronoField.NANO_OF_SECOND, 9, 9, true).appendLiteral('Z').toFormatter(java.util.Locale.ROOT).withZone(java.time.ZoneOffset.UTC).format(i); }
    private static String payload(Map<String, String> fields) {
        try { return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(fields); }
        catch (Exception e) { throw new IllegalStateException("Could not create content-free Security Event", e); }
    }
    private static void requireUuid(String id) { if (!isUuid(id)) throw new IllegalArgumentException("verified immutable User UUID required"); }
    private static boolean isUuid(String id) { try { return id != null && UUID.fromString(id).toString().equals(id); } catch (RuntimeException e) { return false; } }
    private static void requireOpaque(String value, String label) { if (value == null || value.isBlank() || value.length() > 256) throw new IllegalArgumentException(label + " required"); }
    private static void requireReason(String reason) { if (!List.of("LOGOUT", "USER_REQUEST", "CREDENTIAL_REVOKED", "CREDENTIAL_REPLACED", "EXPIRED", "RECOVERY").contains(reason)) throw new IllegalArgumentException("unsupported security reason"); }

    public static final class AuthenticatedOwner {
        private final String userId;
        private final String sessionId;
        private final String credentialId;
        private final String deviceId;
        private final long credentialVersion;
        private AuthenticatedOwner(String userId, String sessionId, String credentialId,
                String deviceId, long credentialVersion) {
            requireUuid(userId); requireOpaque(sessionId, "sessionId");
            this.userId = userId; this.sessionId = sessionId; this.credentialId = credentialId;
            this.deviceId = deviceId; this.credentialVersion = credentialVersion;
        }
        public String userId() { return userId; }
        public String sessionId() { return sessionId; }
        public String credentialId() { return credentialId; }
        public String deviceId() { return deviceId; }
        public long credentialVersion() { return credentialVersion; }
    }
    public static final class SessionLimitReachedException extends RuntimeException {}
    private static final class RetryableIssueConflict extends RuntimeException {
        RetryableIssueConflict(Throwable cause) { super(cause); }
    }
}
