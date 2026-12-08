package com.projectalice.backend.backup.cleanup;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Export-specific Job and due records in the existing Memory Table. */
public final class DynamoDbExportCleanupRepository implements ExportCleanupRepository {
    private static final String JOB_TYPE = "EXPORT_ARTIFACT_CLEANUP_JOB";
    private static final String DUE_TYPE = "EXPORT_ARTIFACT_CLEANUP_DUE";
    private static final String CRYPTO_PK = "MEMORY_OPERATION#BACKUP_CRYPTO#CONTROL";
    private final DynamoDbClient client;
    private final String memoryTable;
    private final String cleanupTable;

    public DynamoDbExportCleanupRepository(DynamoDbClient client, String memoryTable, String cleanupTable) {
        this.client = Objects.requireNonNull(client);
        this.memoryTable = Objects.requireNonNull(memoryTable);
        this.cleanupTable = Objects.requireNonNull(cleanupTable);
        if (memoryTable.isBlank() || cleanupTable.isBlank()) throw new IllegalArgumentException("table must not be blank");
    }

    @Override public List<DueJob> dueJobs(Instant now, int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("limit must be 1..100");
        var response = client.query(QueryRequest.builder().tableName(cleanupTable).consistentRead(true)
                .keyConditionExpression("#pk = :pk AND #sk <= :upper")
                .expressionAttributeNames(Map.of("#pk", "pk", "#sk", "sk"))
                .expressionAttributeValues(Map.of(":pk", s("EXPORT_CLEANUP#DUE"),
                        ":upper", s(duePrefix(now.toEpochMilli()) + "~")))
                .limit(limit).build());
        List<DueJob> jobs = new ArrayList<>();
        for (Map<String, AttributeValue> item : response.items()) {
            if (!DUE_TYPE.equals(str(item, "itemType"))) continue;
            jobs.add(new DueJob(str(item, "operationId"), str(item, "userId")));
        }
        return List.copyOf(jobs);
    }

    @Override public Optional<ExportCleanupJob> claim(String operationId, DistributedLockLease lease, Instant now) {
        ExportCleanupJob current = find(operationId);
        if (current == null || current.complete() || current.dueAt().isAfter(now)) return Optional.empty();
        long nextVersion = current.version() + 1;
        Update update = Update.builder().tableName(cleanupTable).key(jobKey(operationId))
                .updateExpression("SET #owner = :owner, #fence = :fence, #lease = :lease, #version = :next")
                .conditionExpression("#type = :type AND #complete = :false AND #due <= :now AND #version = :version "
                        + "AND (attribute_not_exists(#lease) OR #lease <= :now)")
                .expressionAttributeNames(Map.of("#type", "itemType", "#complete", "complete", "#due", "dueAtEpochMillis",
                        "#version", "version", "#owner", "leaseOwner", "#fence", "leaseFence", "#lease", "leaseExpiresAtEpochMillis"))
                .expressionAttributeValues(Map.of(":type", s(JOB_TYPE), ":false", s("false"),
                        ":now", n(now.toEpochMilli()), ":version", n(current.version()), ":owner", s(lease.ownerId()),
                        ":fence", n(lease.fencingToken().toString()), ":lease", n(lease.expiresAt().toEpochMilli()), ":next", n(nextVersion)))
                .build();
        try {
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(
                    lockCheck(lease, now), TransactWriteItem.builder().update(update).build()).build());
            return Optional.of(find(operationId));
        } catch (TransactionCanceledException contention) { return Optional.empty(); }
    }

    @Override public ExportCleanupJob find(String operationId) {
        Map<String, AttributeValue> item = client.getItem(GetItemRequest.builder().tableName(cleanupTable)
                .key(jobKey(operationId)).consistentRead(true).build()).item();
        if (item == null || item.isEmpty()) return null;
        if (!JOB_TYPE.equals(str(item, "itemType"))) throw new IllegalStateException("invalid Export cleanup record");
        return new ExportCleanupJob(str(item, "operationId"), str(item, "userId"), num(item, "cryptoEpoch"), str(item, "artifactLocator"),
                str(item, "dekReference"), bool(item, "archiveDeleted"), bool(item, "dekDestroyed"), bool(item, "complete"),
                Instant.ofEpochMilli(num(item, "dueAtEpochMillis")), num(item, "retryCount"), nullable(item, "leaseOwner"),
                nullable(item, "leaseFence"), toInstant(nullableLong(item, "leaseExpiresAtEpochMillis")), num(item, "version"));
    }

    @Override public void recordArchiveDeleted(ExportCleanupJob job, DistributedLockLease lease, Instant now) {
        recordStep(job, lease, now, "archiveDeleted");
    }

    @Override public void recordDekDestroyed(ExportCleanupJob job, DistributedLockLease lease, Instant now) {
        recordStep(job, lease, now, "dekDestroyed");
    }

    private void recordStep(ExportCleanupJob job, DistributedLockLease lease, Instant now, String field) {
        boolean already = field.equals("archiveDeleted") ? job.archiveDeleted() : job.dekDestroyed();
        if (already) return;
        Update update = Update.builder().tableName(cleanupTable).key(jobKey(job.operationId()))
                .updateExpression("SET #step = :true, #version = :next")
                .conditionExpression("#type = :type AND #complete = :false AND #owner = :owner AND #fence = :fence AND #version = :version")
                .expressionAttributeNames(Map.of("#step", field, "#type", "itemType", "#complete", "complete",
                        "#owner", "leaseOwner", "#fence", "leaseFence", "#version", "version"))
                .expressionAttributeValues(Map.of(":true", s("true"), ":type", s(JOB_TYPE), ":false", s("false"),
                        ":owner", s(lease.ownerId()), ":fence", n(lease.fencingToken().toString()),
                        ":version", n(job.version()), ":next", n(job.version() + 1))).build();
        client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(lockCheck(lease, now),
                TransactWriteItem.builder().update(update).build()).build());
    }

    @Override public void retry(ExportCleanupJob job, DistributedLockLease lease, Instant now, Instant nextAttempt) {
        String oldDue = dueKey(job.dueAt().toEpochMilli(), job.operationId());
        String newDue = dueKey(nextAttempt.toEpochMilli(), job.operationId());
        Update update = Update.builder().tableName(cleanupTable).key(jobKey(job.operationId()))
                .updateExpression("SET #due = :due, #retry = #retry + :one, #version = :next REMOVE #owner, #fence, #lease")
                .conditionExpression("#type = :type AND #complete = :false AND #owner = :owner AND #fence = :fence AND #version = :version")
                .expressionAttributeNames(Map.of("#type", "itemType", "#complete", "complete", "#due", "dueAtEpochMillis",
                        "#retry", "retryCount", "#version", "version", "#owner", "leaseOwner", "#fence", "leaseFence", "#lease", "leaseExpiresAtEpochMillis"))
                .expressionAttributeValues(Map.of(":type", s(JOB_TYPE), ":false", s("false"), ":due", n(nextAttempt.toEpochMilli()),
                        ":one", n(1), ":next", n(job.version() + 1), ":owner", s(lease.ownerId()),
                        ":fence", n(lease.fencingToken().toString()), ":version", n(job.version()))).build();
        List<TransactWriteItem> actions = new ArrayList<>();
        actions.add(lockCheck(lease, now)); actions.add(TransactWriteItem.builder().update(update).build());
        actions.add(TransactWriteItem.builder().delete(Delete.builder().tableName(cleanupTable).key(dueKeyMap(oldDue)).build()).build());
        actions.add(TransactWriteItem.builder().put(Put.builder().tableName(cleanupTable).item(dueItem(job.userId(), job.operationId(), nextAttempt))
                .conditionExpression("attribute_not_exists(pk)").build()).build());
        client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
    }

    @Override public void complete(ExportCleanupJob job, DistributedLockLease lease, Instant now) {
        if (!job.archiveDeleted() || !job.dekDestroyed()) throw new IllegalStateException("both cleanup steps are required");
        Update jobDone = Update.builder().tableName(cleanupTable).key(jobKey(job.operationId()))
                .updateExpression("SET #complete = :true, #version = :next REMOVE #owner, #fence, #lease")
                .conditionExpression("#type = :type AND #complete = :false AND #archive = :true AND #dek = :true "
                        + "AND #owner = :owner AND #fence = :fence AND #version = :version")
                .expressionAttributeNames(Map.of("#type", "itemType", "#complete", "complete", "#archive", "archiveDeleted",
                        "#dek", "dekDestroyed", "#owner", "leaseOwner", "#fence", "leaseFence", "#version", "version", "#lease", "leaseExpiresAtEpochMillis"))
                .expressionAttributeValues(Map.of(":type", s(JOB_TYPE), ":false", s("false"), ":true", s("true"),
                        ":owner", s(lease.ownerId()), ":fence", n(lease.fencingToken().toString()),
                        ":version", n(job.version()), ":next", n(job.version() + 1))).build();
        Update cryptoFree = Update.builder().tableName(memoryTable).key(Map.of("pk", s(CRYPTO_PK), "sk", s("STATE")))
                .updateExpression("SET #state = :free, #version = #version + :one REMOVE #operation, #ownerType, #epoch, #leaseUntil, #process, #started")
                .conditionExpression("#state = :pending AND #operation = :operation AND #epoch = :epoch")
                .expressionAttributeNames(Map.of("#state", "state", "#version", "controlVersion", "#ownerType", "operationType",
                        "#leaseUntil", "leaseExpiresAtEpochMillis", "#operation", "ownerOperationId", "#epoch", "leaseEpoch",
                        "#process", "processInstance", "#started", "startedAt"))
                .expressionAttributeValues(Map.of(":free", s("FREE"), ":pending", s("CLEANUP_PENDING"),
                        ":operation", s(job.operationId()), ":epoch", n(job.cryptoEpoch()), ":one", n(1))).build();
        client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(lockCheck(lease, now),
                TransactWriteItem.builder().update(jobDone).build(),
                TransactWriteItem.builder().delete(Delete.builder().tableName(cleanupTable)
                        .key(dueKeyMap(dueKey(job.dueAt().toEpochMilli(), job.operationId()))).build()).build(),
                TransactWriteItem.builder().update(cryptoFree).build()).build());
    }

    @Override public List<TransactWriteItem> enqueueActions(
            String userId, String operationId, long cryptoEpoch, String artifactLocator, String dekReference, Instant now) {
        if (userId == null || userId.isBlank() || operationId == null
                || !operationId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("invalid cleanup identity");
        if (cryptoEpoch < 1 || artifactLocator == null || artifactLocator.isBlank() || dekReference == null || dekReference.isBlank())
            throw new IllegalArgumentException("cleanup references are required");
        Map<String, AttributeValue> job = new HashMap<>();
        job.put("pk", s(jobPk(operationId))); job.put("sk", s("JOB")); job.put("itemType", s(JOB_TYPE));
        job.put("schemaVersion", n(1)); job.put("operationId", s(operationId)); job.put("userId", s(userId)); job.put("cryptoEpoch", n(cryptoEpoch));
        job.put("artifactLocator", s(artifactLocator)); job.put("dekReference", s(dekReference));
        job.put("archiveDeleted", s("false")); job.put("dekDestroyed", s("false")); job.put("complete", s("false"));
        job.put("dueAtEpochMillis", n(now.toEpochMilli())); job.put("retryCount", n(0)); job.put("version", n(1));
        Put jobPut = Put.builder().tableName(cleanupTable).item(job).conditionExpression("attribute_not_exists(pk)").build();
        Put duePut = Put.builder().tableName(cleanupTable).item(dueItem(userId, operationId, now))
                .conditionExpression("attribute_not_exists(pk)").build();
        Update crypto = Update.builder().tableName(memoryTable).key(Map.of("pk", s(CRYPTO_PK), "sk", s("STATE")))
                .updateExpression("SET #state = :pending, #version = #version + :one")
                .conditionExpression("#state = :active AND #operation = :operation AND #type = :export AND #epoch = :epoch")
                .expressionAttributeNames(Map.of("#state", "state", "#version", "controlVersion", "#operation", "ownerOperationId", "#type", "operationType", "#epoch", "leaseEpoch"))
                .expressionAttributeValues(Map.of(":pending", s("CLEANUP_PENDING"), ":active", s("ACTIVE"),
                        ":operation", s(operationId), ":export", s("BACKUP_EXPORT"), ":epoch", n(cryptoEpoch), ":one", n(1))).build();
        return List.of(TransactWriteItem.builder().put(jobPut).build(), TransactWriteItem.builder().put(duePut).build(),
                TransactWriteItem.builder().update(crypto).build());
    }

    private TransactWriteItem lockCheck(DistributedLockLease lease, Instant now) {
        byte[] bytes = lease.userId().getBytes(StandardCharsets.UTF_8);
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ConditionCheck check = ConditionCheck.builder().tableName(memoryTable)
                .key(Map.of("pk", s("MEMORY_OPERATION#LOCK#" + encoded), "sk", s("STATE")))
                .conditionExpression("#owner = :owner AND #fence = :fence AND #lease > :now")
                .expressionAttributeNames(Map.of("#owner", "ownerId", "#fence", "fencingToken", "#lease", "leaseExpiresAtEpochMillis"))
                .expressionAttributeValues(Map.of(":owner", s(lease.ownerId()), ":fence", n(lease.fencingToken().toString()),
                        ":now", n(now.toEpochMilli()))).build();
        return TransactWriteItem.builder().conditionCheck(check).build();
    }

    private Map<String, AttributeValue> dueItem(String userId, String operationId, Instant due) {
        return Map.of("pk", s("EXPORT_CLEANUP#DUE"), "sk", s(dueKey(due.toEpochMilli(), operationId)),
                "itemType", s(DUE_TYPE), "operationId", s(operationId), "userId", s(userId), "dueAtEpochMillis", n(due.toEpochMilli()));
    }
    private static Map<String, AttributeValue> jobKey(String operationId) { return Map.of("pk", s(jobPk(operationId)), "sk", s("JOB")); }
    private static String jobPk(String operationId) { return "MEMORY_OPERATION#EXPORT_CLEANUP#" + operationId; }
    private static String duePrefix(long epochMillis) { return String.format(java.util.Locale.ROOT, "%020d#", epochMillis); }
    private static String dueKey(long epochMillis, String operationId) { return duePrefix(epochMillis) + operationId; }
    private static Map<String, AttributeValue> dueKeyMap(String sk) { return Map.of("pk", s("EXPORT_CLEANUP#DUE"), "sk", s(sk)); }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
    private static AttributeValue n(String value) { return AttributeValue.builder().n(value).build(); }
    private static String str(Map<String, AttributeValue> item, String key) { var v=item.get(key); if(v==null||v.s()==null) throw new IllegalStateException("malformed cleanup record"); return v.s(); }
    private static String nullable(Map<String, AttributeValue> item, String key) { var v=item.get(key); return v==null?null:v.s(); }
    private static long num(Map<String, AttributeValue> item, String key) { var v=item.get(key); if(v==null||v.n()==null) throw new IllegalStateException("malformed cleanup record"); return Long.parseLong(v.n()); }
    private static Long nullableLong(Map<String, AttributeValue> item, String key) { var v=item.get(key); return v==null||v.n()==null?null:Long.parseLong(v.n()); }
    private static Instant toInstant(Long value) { return value == null ? null : Instant.ofEpochMilli(value); }
    private static boolean bool(Map<String, AttributeValue> item, String key) { return Boolean.parseBoolean(str(item,key)); }
}
