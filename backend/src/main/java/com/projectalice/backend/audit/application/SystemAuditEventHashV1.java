package com.projectalice.backend.audit.application;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditScope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.erdtman.jcs.JsonCanonicalizer;

/** Independent integrity contract for the Phase 2 Security Event catalog. */
public final class SystemAuditEventHashV1 {
    public static final String VERSION = "SYSTEM_SHA256_V1";
    private static final JsonFactory FACTORY = JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final ObjectMapper JSON = new ObjectMapper(FACTORY);
    private static final DateTimeFormatter TS = new DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 9, 9, true).appendLiteral('Z').toFormatter(Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Map<String, Set<String>> PAYLOAD_FIELDS = Map.ofEntries(
            Map.entry("SECURITY_AUTHENTICATION_REJECTED", Set.of("reasonCode", "occurredAt")),
            Map.entry("SECURITY_AUTHORIZATION_REJECTED", Set.of("actionCode", "resourceType", "reasonCode", "occurredAt")),
            Map.entry("SECURITY_CREDENTIAL_REGISTERED", Set.of("credentialId", "occurredAt")),
            Map.entry("SECURITY_CREDENTIAL_ROTATED", Set.of("credentialId", "occurredAt")),
            Map.entry("SECURITY_CREDENTIAL_REVOKED", Set.of("credentialId", "reasonCode", "occurredAt")),
            Map.entry("SECURITY_SESSION_ISSUED", Set.of("sessionId", "credentialId", "occurredAt")),
            Map.entry("SECURITY_SESSION_REVOKED", Set.of("sessionId", "reasonCode", "occurredAt")),
            Map.entry("SECURITY_RECOVERY_SUCCEEDED", Set.of("recoveryId", "method", "occurredAt")),
            Map.entry("SECURITY_RECOVERY_FAILED", Set.of("reasonCode", "occurredAt")),
            Map.entry("PRIVACY_PERMISSION_CHANGED", Set.of("providerId", "dataCategory", "purpose", "previousStatus", "newStatus", "permissionVersion", "reasonCode", "occurredAt")),
            Map.entry("PRIVACY_DISPATCH_REJECTED", Set.of("dispatchId", "providerId", "dataCategory", "purpose", "permissionVersion", "reasonCode", "occurredAt")),
            Map.entry("PRIVACY_DISPATCH_OUTCOME_UNKNOWN", Set.of("dispatchId", "providerId", "dataCategory", "purpose", "permissionVersion", "occurredAt")),
            Map.entry("SECURITY_WORKER_ACTION", Set.of("workerType", "action", "result", "reasonCode", "occurredAt")));
    private static final Set<String> SYSTEM_EVENTS = Set.of("SECURITY_AUTHENTICATION_REJECTED", "SECURITY_RECOVERY_FAILED");
    private static final Set<String> REASONS = Set.of("SECURITY_AUTHENTICATION_4010", "SECURITY_AUTHORIZATION_4030", "PRIVACY_PERMISSION_4030", "SECURITY_AUTHORITY_5030", "LOGOUT", "USER_REQUEST", "CREDENTIAL_REVOKED", "CREDENTIAL_REPLACED", "EXPIRED", "RECOVERY", "GRANT", "DENY", "REVOKE");
    private static final Set<String> ACTIONS = Set.of("READ", "CREATE", "UPDATE", "REVOKE", "GRANT", "DENY", "RESERVE", "EXECUTE");
    private static final Set<String> RESOURCES = Set.of("CREDENTIAL", "SESSION", "RECOVERY_CODE", "PERMISSION", "DISPATCH", "USER_DATA");
    private static final Set<String> WORKERS = Set.of("OPERATION", "RECOVERY", "NOTIFICATION", "BACKUP_RESTORE", "AUDIT", "DISPATCH");
    private SystemAuditEventHashV1() {}

    public enum Verification { VALID, MISMATCH, UNSUPPORTED_VERSION, INVALID_EVENT, VERIFICATION_ERROR }
    public static AuditEvent withHash(AuditEvent event) {
        if (event == null || event.eventHash() != null || event.hashVersion() != null) throw new IllegalArgumentException("Expected unhashed Security Event");
        String digest = digest(canonicalJson(event));
        return copy(event, digest, VERSION);
    }
    public static Verification verify(AuditEvent event) {
        if (event == null) return Verification.INVALID_EVENT;
        if (!VERSION.equals(event.hashVersion())) return event.hashVersion() == null ? Verification.INVALID_EVENT : Verification.UNSUPPORTED_VERSION;
        if (event.eventHash() == null || !event.eventHash().matches("[0-9a-f]{64}")) return Verification.INVALID_EVENT;
        try {
            return MessageDigest.isEqual(digest(canonicalJson(event)).getBytes(StandardCharsets.US_ASCII), event.eventHash().getBytes(StandardCharsets.US_ASCII))
                    ? Verification.VALID : Verification.MISMATCH;
        } catch (IllegalArgumentException e) { return Verification.INVALID_EVENT; }
        catch (RuntimeException e) { return Verification.VERIFICATION_ERROR; }
    }
    public static String canonicalJson(AuditEvent e) {
        if (e.scope() == null || e.schemaVersion() != 1 || e.payloadVersion() != 1 || e.sequence() < 1
                || e.eventId() == null || e.eventId().isBlank() || e.timestamp() == null || !PAYLOAD_FIELDS.containsKey(e.eventType())) throw new IllegalArgumentException("Invalid System Security Event");
        boolean system = SYSTEM_EVENTS.contains(e.eventType());
        boolean workerAction = "SECURITY_WORKER_ACTION".equals(e.eventType());
        if ((system && (e.scope() != AuditScope.SYSTEM || e.userId() != null))
                || (!system && !workerAction && e.scope() != AuditScope.USER)
                || (e.scope() == AuditScope.USER && (e.userId() == null || e.userId().isBlank()))) throw new IllegalArgumentException("Security Event scope mismatch");
        if (e.scope() == AuditScope.USER) {
            try { if (!java.util.UUID.fromString(e.userId()).toString().equals(e.userId())) throw new IllegalArgumentException("Invalid User ID"); }
            catch (RuntimeException ex) { throw new IllegalArgumentException("Invalid User ID", ex); }
        }
        JsonNode payload = parsePayload(e);
        ObjectNode n = JSON.createObjectNode();
        n.put("hashVersion", VERSION); n.put("scopeType", e.scope().name());
        n.put("eventId", e.eventId()); n.put("userId", e.userId()); n.put("sequence", Long.toString(e.sequence()));
        n.put("eventType", e.eventType()); nullable(n,"severity",e.severity()); nullable(n,"actorType",e.actorType()); nullable(n,"actorId",e.actorId());
        nullable(n,"targetType",e.targetType()); nullable(n,"targetId",e.targetId()); nullable(n,"operationId",e.operationId());
        nullable(n,"recoveryId",e.recoveryId()); nullable(n,"correlationId",e.correlationId()); n.put("timestamp", TS.format(e.timestamp()));
        n.put("schemaVersion", Integer.toString(e.schemaVersion())); n.set("payload", payload); n.put("payloadVersion", Integer.toString(e.payloadVersion()));
        try { return new JsonCanonicalizer(JSON.writeValueAsString(n)).getEncodedString(); }
        catch (Exception ex) { throw new IllegalArgumentException("Cannot canonicalize Security Event", ex); }
    }
    private static JsonNode parsePayload(AuditEvent e) {
        if (e.payload() == null) throw new IllegalArgumentException("Missing payload");
        try (var parser = FACTORY.createParser(e.payload())) {
            JsonNode node = JSON.readTree(parser);
            if (node == null || !node.isObject() || parser.nextToken() != null || node.size() != PAYLOAD_FIELDS.get(e.eventType()).size()) throw new IllegalArgumentException("Invalid payload");
            Set<String> names = new java.util.HashSet<>(); node.fieldNames().forEachRemaining(names::add);
            if (!names.equals(PAYLOAD_FIELDS.get(e.eventType()))) throw new IllegalArgumentException("Invalid payload fields");
            var it = node.fields(); while (it.hasNext()) { var f=it.next(); if (!f.getValue().isTextual() || f.getValue().textValue().isBlank() || f.getValue().textValue().length()>256) throw new IllegalArgumentException("Payload values must be bounded strings"); }
            if (node.has("reasonCode") && !REASONS.contains(node.get("reasonCode").textValue())) throw new IllegalArgumentException("Invalid reason code");
            if (node.has("actionCode") && !ACTIONS.contains(node.get("actionCode").textValue())) throw new IllegalArgumentException("Invalid action code");
            if (node.has("resourceType") && !RESOURCES.contains(node.get("resourceType").textValue())) throw new IllegalArgumentException("Invalid resource type");
            if (node.has("workerType") && !WORKERS.contains(node.get("workerType").textValue())) throw new IllegalArgumentException("Invalid worker type");
            if (node.has("result") && !Set.of("SUCCEEDED","FAILED","DENIED","UNKNOWN").contains(node.get("result").textValue())) throw new IllegalArgumentException("Invalid result");
            if (node.has("previousStatus") && !Set.of("GRANTED","DENIED").contains(node.get("previousStatus").textValue())) throw new IllegalArgumentException("Invalid permission status");
            if (node.has("newStatus") && !Set.of("GRANTED","DENIED").contains(node.get("newStatus").textValue())) throw new IllegalArgumentException("Invalid permission status");
            if (node.has("permissionVersion") && !node.get("permissionVersion").textValue().matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid permission version");
            if (node.has("occurredAt")) {
                String occurredAt = node.get("occurredAt").textValue();
                if (!TS.format(java.time.Instant.parse(occurredAt)).equals(occurredAt)) throw new IllegalArgumentException("Invalid occurredAt");
            }
            if (node.has("action") && !Set.of("CAPABILITY_CHECK", "USER_SCOPE_CHECK", "PERMISSION_CHECK").contains(node.get("action").textValue())) throw new IllegalArgumentException("Invalid worker action");
            return node;
        } catch (Exception ex) { if (ex instanceof IllegalArgumentException iae) throw iae; throw new IllegalArgumentException("Invalid payload", ex); }
    }
    private static AuditEvent copy(AuditEvent e,String hash,String version) { return new AuditEvent(e.eventId(),e.userId(),e.sequence(),e.eventType(),e.severity(),e.actorType(),e.actorId(),e.targetType(),e.targetId(),e.operationId(),e.recoveryId(),e.correlationId(),e.timestamp(),e.schemaVersion(),e.payload(),hash,version,e.scope(),e.payloadVersion()); }
    private static void nullable(ObjectNode n,String k,String v) { if(v==null)n.putNull(k); else n.put(k,v); }
    private static String digest(String s) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); } }
}
