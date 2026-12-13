package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.application.port.AuditRepository.OpaquePageCursor;
import com.projectalice.backend.audit.application.port.AuditRepository.OutboxPage;
import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.AuditEventIntegrity;
import com.projectalice.backend.audit.application.AuditBackoffPolicy;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

public final class DynamoDbAuditRepository implements AuditRepository {
            private static final Set<String> APPROVED_TEMPORARY_CODES = Set.of(
                    "TransactionConflict", "ProvisionedThroughputExceeded", "ThrottlingError");
        private static final long LEASE_MILLIS = 60_000;
    private final DynamoDbClient client;
    private final AuditTableNames tableNames;

    /** Executes the normal delivery transaction after re-reading the claimed outbox and cursor. */
    public UpdateOutcome deliver(Claim claim, Instant now) {
        return deliver(claim, now, null);
    }

    /** Delivery path with deterministic retry scheduling for classified service failures. */
    public UpdateOutcome deliver(Claim claim, Instant now, AuditBackoffPolicy backoffPolicy) {
        Objects.requireNonNull(claim, "claim must not be null");
        Objects.requireNonNull(now, "now must not be null");
        final Optional<AuditOutbox> current;
        try {
            current = findOutbox(claim.ref());
        } catch (IllegalArgumentException exception) {
            return persistHold(claim, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        } catch (SdkException exception) {
            return persistHold(claim, "AUDIT_CLASSIFICATION_UNKNOWN", now);
        }
        if (current.isEmpty()) return UpdateOutcome.NOT_ELIGIBLE;
        AuditOutbox outbox = current.get();
        if (outbox.eventSnapshot() == null) {
            return persistHold(claim, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        }
        AuditEvent event = outbox.eventSnapshot().event();
        com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification verification = AuditEventIntegrity.verify(event);
        if (verification != com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification.VALID) {
            return verification == com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification.INVALID_EVENT
                    ? (markFailed(claim, "INVALID_EVENT", now) == UpdateOutcome.OUTCOME_UNKNOWN
                            ? UpdateOutcome.OUTCOME_UNKNOWN : UpdateOutcome.NOT_ELIGIBLE)
                    : persistHold(claim, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        }
        // A snapshot is the sole complete event source. Verify its mapper round-trip and
        // strict agreement with the persisted Outbox before constructing any writes.
        AuditEvent roundTrip = DynamoDbAuditMapper.toEvent(DynamoDbAuditMapper.eventItem(event));
        if (!event.equals(roundTrip)) return persistHold(claim, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        Optional<AuditDeliveryCursor> cursor = findCursor(outbox.scope(), outbox.userId());
        long delivered = cursor.map(AuditDeliveryCursor::lastDeliveredSequence).orElse(0L);
        if (outbox.sequence() != delivered + 1) return UpdateOutcome.NOT_ELIGIBLE;
        final TransactWriteItemsRequest request;
        try {
            request = TransactWriteItemsRequest.builder()
                    .transactItems(DynamoDbAuditDeliveryTransaction.buildVerified(
                            tableNames, outbox, claim, cursor, now)).build();
        } catch (IllegalArgumentException exception) {
            return UpdateOutcome.NOT_ELIGIBLE;
        }
        try {
            client.transactWriteItems(request);
            return UpdateOutcome.APPLIED;
        } catch (software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException exception) {
            return UpdateOutcome.NOT_ELIGIBLE;
        } catch (TransactionCanceledException exception) {
            var reasons = exception.cancellationReasons();
            if (reasons == null || reasons.size() != 3 || reasons.stream().anyMatch(java.util.Objects::isNull)) {
                return backoffPolicy == null ? UpdateOutcome.NOT_ELIGIBLE
                        : persistHold(claim, "AUDIT_CLASSIFICATION_UNKNOWN", now);
            }
            boolean unknownReason = reasons.stream().map(
                    software.amazon.awssdk.services.dynamodb.model.CancellationReason::code)
                    .anyMatch(code -> code == null || (!"None".equals(code)
                            && !"ConditionalCheckFailed".equals(code)
                            && !APPROVED_TEMPORARY_CODES.contains(code)));
            if (unknownReason) {
                return backoffPolicy == null ? UpdateOutcome.NOT_ELIGIBLE
                        : persistHold(claim, "AUDIT_CLASSIFICATION_UNKNOWN", now);
            }
            if (reasons.stream().anyMatch(reason -> "ConditionalCheckFailed".equals(reason.code()))) {
                return UpdateOutcome.NOT_ELIGIBLE;
            }
            String temporaryCode = reasons.stream().map(software.amazon.awssdk.services.dynamodb.model.CancellationReason::code)
                    .filter(APPROVED_TEMPORARY_CODES::contains).findFirst().orElse(null);
            if (temporaryCode != null && backoffPolicy != null) {
                return persistTemporaryFailure(claim, outbox, temporaryCode, now, backoffPolicy);
            }
            return backoffPolicy == null ? UpdateOutcome.NOT_ELIGIBLE
                    : persistHold(claim, "AUDIT_CLASSIFICATION_UNKNOWN", now);
        } catch (SdkException exception) {
            if (exception instanceof software.amazon.awssdk.services.dynamodb.model.DynamoDbException dynamo) {
                String code = dynamo.awsErrorDetails() == null ? null : dynamo.awsErrorDetails().errorCode();
                if ("AccessDeniedException".equals(code)) throw exception;
                if (code != null && APPROVED_TEMPORARY_CODES.contains(code) && backoffPolicy != null) {
                    return persistTemporaryFailure(claim, outbox, code, now, backoffPolicy);
                }
                if ("ValidationException".equals(code)) throw exception;
            }
            return backoffPolicy == null ? UpdateOutcome.OUTCOME_UNKNOWN
                    : persistHold(claim, "AUDIT_TRANSACTION_RESULT_UNKNOWN", now);
        }
    }

    private UpdateOutcome persistTemporaryFailure(Claim claim, AuditOutbox outbox, String code,
            Instant now, AuditBackoffPolicy policy) {
        if (outbox.attemptCount() >= AuditBackoffPolicy.MAX_RETRIES) {
            UpdateOutcome updated = markFailed(claim, code, now);
            return updated == UpdateOutcome.OUTCOME_UNKNOWN ? updated : UpdateOutcome.NOT_ELIGIBLE;
        }
        Instant next = policy.nextRetryAt(now, outbox.attemptCount()).orElseThrow();
        UpdateOutcome updated = scheduleRetry(claim, code, next, now);
        return updated == UpdateOutcome.OUTCOME_UNKNOWN ? updated : UpdateOutcome.NOT_ELIGIBLE;
    }

    private UpdateOutcome persistHold(Claim claim, String code, Instant now) {
        UpdateOutcome updated = hold(claim, code, now);
        return updated == UpdateOutcome.OUTCOME_UNKNOWN ? updated : UpdateOutcome.NOT_ELIGIBLE;
    }

    public DynamoDbAuditRepository(DynamoDbClient client, AuditTableNames tableNames) {
        this.client = Objects.requireNonNull(client, "client must not be null");
        this.tableNames = Objects.requireNonNull(tableNames, "tableNames must not be null");
    }

    /** Persist a confirmed temporary failure without consuming another retry slot. */
    public UpdateOutcome scheduleRetry(Claim claim, String errorCode, Instant nextRetryAt, Instant now) {
        Objects.requireNonNull(nextRetryAt, "nextRetryAt must not be null");
        if (!APPROVED_TEMPORARY_CODES.contains(errorCode) || !nextRetryAt.isAfter(now)) {
            throw new IllegalArgumentException("retry requires an approved code and future retry time");
        }
        return updateClaimState(claim, now,
                "SET #status = :retryWait, #error = :error, #retryAt = :retryAt, #updated = :updated",
                Map.of(":retryWait", DynamoDbAuditKeys.s(AuditOutboxStatus.RETRY_WAIT.name()),
                        ":error", DynamoDbAuditKeys.s(errorCode),
                        ":retryAt", DynamoDbAuditKeys.n(nextRetryAt.toEpochMilli()),
                        ":updated", DynamoDbAuditKeys.s(now.toString())), true);
    }

    /** Persist a confirmed permanent Event failure; FAILED never receives a TTL. */
    public UpdateOutcome markFailed(Claim claim, String errorCode, Instant now) {
        if (errorCode == null || errorCode.isBlank()) throw new IllegalArgumentException("error code is required");
        return updateClaimState(claim, now,
                "SET #status = :failed, #error = :error, #updated = :updated REMOVE #retryAt",
                Map.of(":failed", DynamoDbAuditKeys.s(AuditOutboxStatus.FAILED.name()),
                        ":error", DynamoDbAuditKeys.s(errorCode), ":updated", DynamoDbAuditKeys.s(now.toString())), false);
    }

    /** Persist a hold using RETRY_WAIT and a code that is excluded from ordinary retry claims. */
    public UpdateOutcome hold(Claim claim, String holdCode, Instant now) {
        if (!Set.of("AUDIT_CLASSIFICATION_UNKNOWN", "AUDIT_TRANSACTION_RESULT_UNKNOWN",
                "AUDIT_INTEGRITY_REVIEW_REQUIRED").contains(holdCode)) {
            throw new IllegalArgumentException("unsupported audit hold code");
        }
        return updateClaimState(claim, now,
                "SET #status = :retryWait, #error = :error, #updated = :updated REMOVE #retryAt",
                Map.of(":retryWait", DynamoDbAuditKeys.s(AuditOutboxStatus.RETRY_WAIT.name()),
                        ":error", DynamoDbAuditKeys.s(holdCode), ":updated", DynamoDbAuditKeys.s(now.toString())), false);
    }

    @Override
    public UpdateOutcome holdReconciliation(ReconciliationClaim claim, String holdCode, Instant now) {
        Objects.requireNonNull(claim, "claim must not be null");
        if (!Set.of("AUDIT_CLASSIFICATION_UNKNOWN", "AUDIT_TRANSACTION_RESULT_UNKNOWN",
                "AUDIT_INTEGRITY_REVIEW_REQUIRED").contains(holdCode)) {
            throw new IllegalArgumentException("unsupported audit hold code");
        }
        Map<String, String> names = baseNames();
        names.put("#status", "status"); names.put("#owner", "claimOwnerId");
        names.put("#epoch", "claimEpoch"); names.put("#lease", "leaseExpiresAtEpochMillis");
        names.put("#purpose", "claimPurpose"); names.put("#error", "lastErrorCode");
        names.put("#retryAt", "nextRetryAtEpochMillis"); names.put("#updated", "updatedAt");
        Map<String, AttributeValue> values = baseValues(claim.ref());
        values.put(":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()));
        values.put(":owner", DynamoDbAuditKeys.s(claim.ownerId().toString()));
        values.put(":epoch", DynamoDbAuditKeys.n(claim.epoch()));
        values.put(":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli()));
        values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
        values.put(":purpose", DynamoDbAuditKeys.s(ClaimPurpose.RECONCILIATION.name()));
        values.put(":retryWait", DynamoDbAuditKeys.s(AuditOutboxStatus.RETRY_WAIT.name()));
        values.put(":error", DynamoDbAuditKeys.s(holdCode));
        values.put(":updated", DynamoDbAuditKeys.s(now.toString()));
        return update(claim.ref(), names, values, identityCondition(claim.ref())
                        + " AND #status = :processing AND #owner = :owner AND #epoch = :epoch"
                        + " AND #lease = :lease AND #lease > :now AND #purpose = :purpose",
                "SET #status = :retryWait, #error = :error, #updated = :updated REMOVE #retryAt");
    }

    public UpdateOutcome markFailedReconciliation(ReconciliationClaim claim, String errorCode, Instant now) {
        Objects.requireNonNull(claim, "claim must not be null");
        if (!"INVALID_EVENT".equals(errorCode)) throw new IllegalArgumentException("unsupported reconciliation failure");
        Map<String, String> names = baseNames();
        names.put("#status", "status"); names.put("#owner", "claimOwnerId");
        names.put("#epoch", "claimEpoch"); names.put("#lease", "leaseExpiresAtEpochMillis");
        names.put("#purpose", "claimPurpose"); names.put("#error", "lastErrorCode");
        names.put("#retryAt", "nextRetryAtEpochMillis"); names.put("#updated", "updatedAt");
        Map<String, AttributeValue> values = baseValues(claim.ref());
        values.put(":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()));
        values.put(":owner", DynamoDbAuditKeys.s(claim.ownerId().toString()));
        values.put(":epoch", DynamoDbAuditKeys.n(claim.epoch()));
        values.put(":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli()));
        values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
        values.put(":purpose", DynamoDbAuditKeys.s(ClaimPurpose.RECONCILIATION.name()));
        values.put(":failed", DynamoDbAuditKeys.s(AuditOutboxStatus.FAILED.name()));
        values.put(":error", DynamoDbAuditKeys.s(errorCode));
        values.put(":updated", DynamoDbAuditKeys.s(now.toString()));
        return update(claim.ref(), names, values, identityCondition(claim.ref())
                        + " AND #status = :processing AND #owner = :owner AND #epoch = :epoch"
                        + " AND #lease = :lease AND #lease > :now AND #purpose = :purpose",
                "SET #status = :failed, #error = :error, #updated = :updated REMOVE #retryAt");
    }

    public DynamoDbAuditReconciliationReader.Snapshot readReconciliation(OutboxRef ref, Instant timestamp) {
        return new DynamoDbAuditReconciliationReader(client, tableNames).read(ref, timestamp);
    }

    /** Strongly locate the predecessor without a GSI or table scan. */
    public Optional<AuditOutbox> findOutboxForSequence(String userId, long sequence) {
        return findOutboxForSequence(AuditScope.USER, userId, sequence);
    }
    public Optional<AuditOutbox> findSystemOutboxForSequence(long sequence) {
        return findOutboxForSequence(AuditScope.SYSTEM, null, sequence);
    }
    private Optional<AuditOutbox> findOutboxForSequence(AuditScope scope, String userId, long sequence) {
        if (sequence < 1 || (scope == AuditScope.USER && (userId == null || userId.isBlank()))) throw new IllegalArgumentException("invalid outbox identity");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM predecessor cannot have userId");
        String prefix = (scope == AuditScope.USER ? "USER#" + DynamoDbAuditKeys.encodedUserId(userId) : "SYSTEM") + "#SEQ#" + "%020d".formatted(sequence) + "#";
        AuditOutbox match = null;
        for (int shard = 0; shard < 8; shard++) {
            var response = client.query(software.amazon.awssdk.services.dynamodb.model.QueryRequest.builder()
                    .tableName(tableNames.coordinationTableName())
                    .keyConditionExpression("#pk = :pk AND begins_with(#sk, :prefix)")
                    .expressionAttributeNames(Map.of("#pk", "pk", "#sk", "sk"))
                    .expressionAttributeValues(Map.of(
                            ":pk", DynamoDbAuditKeys.s("OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard)),
                            ":prefix", DynamoDbAuditKeys.s(prefix)))
                    .consistentRead(true).limit(2).build());
            for (Map<String, AttributeValue> item : response.items()) {
                if (match != null) throw new IllegalStateException("multiple outboxes share a user sequence");
                match = DynamoDbAuditMapper.toOutbox(item);
            }
            if (response.lastEvaluatedKey() != null && !response.lastEvaluatedKey().isEmpty()) {
                throw new IllegalStateException("sequence predecessor query exceeded its bounded result");
            }
        }
        return Optional.ofNullable(match);
    }

    private UpdateOutcome updateClaimState(Claim claim, Instant now, String update,
            Map<String, AttributeValue> stateValues, boolean requireFiveAttempts) {
        Objects.requireNonNull(claim, "claim must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Map<String, String> names = new HashMap<>(Map.ofEntries(
                Map.entry("#pk", "pk"), Map.entry("#sk", "sk"), Map.entry("#user", "userId"), Map.entry("#scope", "scopeType"),
                Map.entry("#sequence", "sequence"), Map.entry("#event", "eventId"),
                Map.entry("#status", "status"), Map.entry("#owner", "claimOwnerId"),
                Map.entry("#epoch", "claimEpoch"), Map.entry("#lease", "leaseExpiresAtEpochMillis"),
                Map.entry("#purpose", "claimPurpose"), Map.entry("#error", "lastErrorCode"),
                Map.entry("#retryAt", "nextRetryAtEpochMillis"), Map.entry("#updated", "updatedAt")));
        Map<String, AttributeValue> values = baseValues(claim.ref());
        values.putAll(Map.of(
                ":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()),
                ":owner", DynamoDbAuditKeys.s(claim.ownerId().toString()),
                ":epoch", DynamoDbAuditKeys.n(claim.epoch()),
                ":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli()),
                ":now", DynamoDbAuditKeys.n(now.toEpochMilli()),
                ":delivery", DynamoDbAuditKeys.s(ClaimPurpose.DELIVERY.name())));
        values.putAll(stateValues);
        String condition = identityCondition(claim.ref()) + " AND #status = :processing"
                + " AND #owner = :owner AND #epoch = :epoch AND #lease = :lease AND #lease > :now"
                + " AND #purpose = :delivery";
        if (requireFiveAttempts) {
            names.put("#attempt", "attemptCount");
            values.put(":maxAttempts", DynamoDbAuditKeys.n(5));
            condition += " AND #attempt < :maxAttempts";
        }
        try {
            client.updateItem(UpdateItemRequest.builder().tableName(tableNames.coordinationTableName())
                    .key(DynamoDbAuditKeys.outboxKey(claim.ref().scope(), claim.ref().userId(), claim.ref().sequence(), claim.ref().eventId()))
                    .conditionExpression(condition).updateExpression(update)
                    .expressionAttributeNames(names).expressionAttributeValues(values).build());
            return UpdateOutcome.APPLIED;
        } catch (software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException exception) {
            return UpdateOutcome.NOT_ELIGIBLE;
        } catch (SdkException exception) {
            if (exception instanceof software.amazon.awssdk.services.dynamodb.model.DynamoDbException dynamo) {
                String code = dynamo.awsErrorDetails() == null ? null : dynamo.awsErrorDetails().errorCode();
                if ("AccessDeniedException".equals(code) || "ValidationException".equals(code)) throw exception;
            }
            return UpdateOutcome.OUTCOME_UNKNOWN;
        }
    }

    @Override
    public Optional<AuditSequence> findSequence(String userId) {
        return findSequence(AuditScope.USER, userId);
    }
    public Optional<AuditSequence> findSystemSequence() { return findSequence(AuditScope.SYSTEM, null); }
    private Optional<AuditSequence> findSequence(AuditScope scope, String userId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(scope, userId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toSequence(response.item()));
    }

    @Override
    public Optional<AuditOutbox> findOutbox(String userId, long sequence, String eventId) {
        return findOutbox(new OutboxRef(userId, sequence, eventId));
    }
    public Optional<AuditOutbox> findSystemOutbox(long sequence, String eventId) {
        return findOutbox(new OutboxRef(null, sequence, eventId, AuditScope.SYSTEM));
    }
    private Optional<AuditOutbox> findOutbox(OutboxRef ref) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.outboxKey(ref.scope(), ref.userId(), ref.sequence(), ref.eventId()))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toOutbox(response.item()));
    }

    @Override
    public Optional<AuditDeliveryCursor> findCursor(String userId) {
        return findCursor(AuditScope.USER, userId);
    }
    public Optional<AuditDeliveryCursor> findSystemCursor() { return findCursor(AuditScope.SYSTEM, null); }
    private Optional<AuditDeliveryCursor> findCursor(AuditScope scope, String userId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(scope, userId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toCursor(response.item()));
    }

    @Override
    public Optional<AuditEvent> findEvent(String userId, java.time.Instant timestamp, String eventId) {
        return findEvent(AuditScope.USER, userId, timestamp, eventId);
    }
    public Optional<AuditEvent> findSystemEvent(java.time.Instant timestamp, String eventId) {
        return findEvent(AuditScope.SYSTEM, null, timestamp, eventId);
    }
    private Optional<AuditEvent> findEvent(AuditScope scope, String userId, java.time.Instant timestamp, String eventId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.eventTableName())
                .key(DynamoDbAuditKeys.eventKey(scope, userId, timestamp, eventId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toEvent(response.item()));
    }

    @Override
    public boolean saveEventIfAbsent(AuditEvent event) {
        if (AuditEventIntegrity.verify(event) != com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification.VALID) {
            throw new IllegalArgumentException("Only an integrity-verified Audit Event can be saved");
        }
        Put put = Put.builder()
                .tableName(tableNames.eventTableName())
                .item(DynamoDbAuditMapper.eventItem(event))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        try {
            client.transactWriteItems(TransactWriteItemsRequest.builder()
                    .transactItems(java.util.List.of(TransactWriteItem.builder().put(put).build()))
                    .build());
            return true;
        } catch (TransactionCanceledException exception) {
            var reasons = exception.cancellationReasons();
            if (reasons != null && reasons.size() == 1 && reasons.get(0) != null
                    && "ConditionalCheckFailed".equals(reasons.get(0).code())) {
                return false;
            }
            throw exception;
        }
    }

    @Override
    public OutboxPage pageOutboxShard(int shard, int limit, OpaquePageCursor cursor) {
        if (shard < 0 || shard > 7) throw new IllegalArgumentException("invalid shard");
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("invalid page size");
        Map<String, AttributeValue> exclusiveStartKey = DynamoDbOpaquePageCursorCodec.decode(cursor);
        if (exclusiveStartKey != null && exclusiveStartKey.containsKey("pk")) {
            AttributeValue cursorPk = exclusiveStartKey.get("pk");
            String expectedPk = "OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard);
            if (cursorPk == null || cursorPk.s() == null || !expectedPk.equals(cursorPk.s())) {
                throw new IllegalArgumentException("Opaque cursor belongs to a different shard");
            }
        }
        var request = software.amazon.awssdk.services.dynamodb.model.QueryRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .keyConditionExpression("#pk = :pk")
                .expressionAttributeNames(Map.of("#pk", "pk"))
                .expressionAttributeValues(Map.of(":pk", AttributeValue.builder()
                        .s("OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard)).build()))
                .exclusiveStartKey(exclusiveStartKey == null || exclusiveStartKey.isEmpty()
                        ? null : exclusiveStartKey)
                .limit(limit)
                .consistentRead(true)
                .build();
        var response = client.query(request);
        java.util.List<AuditOutbox> items = response.items().stream()
                .map(DynamoDbAuditMapper::toOutbox)
                .toList();
        OpaquePageCursor nextCursor = DynamoDbOpaquePageCursorCodec.encode(response.lastEvaluatedKey());
        return new OutboxPage(items, nextCursor);
    }

        @Override
        public UpdateResult<Claim> claimInitial(AuditOutbox observed, UUID workerId, Instant now) {
                requireObserved(observed, workerId, now);
                if (observed.status() != AuditOutboxStatus.PENDING || observed.attemptCount() != 0) {
                        return notEligible();
                }
                return claim(observed, workerId, now, false, false);
        }

        @Override
        public UpdateResult<Claim> claimRetry(AuditOutbox observed, UUID workerId, Instant now) {
                requireObserved(observed, workerId, now);
                String code = observed.lastErrorCode();
                if (observed.status() != AuditOutboxStatus.RETRY_WAIT || code == null
                                || !APPROVED_TEMPORARY_CODES.contains(code) || observed.nextRetryAt() == null
                                || observed.nextRetryAt().toEpochMilli() > now.toEpochMilli()
                                || observed.attemptCount() >= 5) {
                        return notEligible();
                }
                return claim(observed, workerId, now, true, false);
        }

        @Override
        public UpdateResult<ReconciliationClaim> reclaimExpiredForReconciliation(
                        AuditOutbox observed, UUID workerId, Instant now) {
                requireObserved(observed, workerId, now);
                boolean expiredProcessing = observed.status() == AuditOutboxStatus.PROCESSING
                                && observed.claimOwnerId() != null && !observed.claimOwnerId().isBlank()
                                && observed.leaseExpiresAt() != null
                                && observed.leaseExpiresAt().toEpochMilli() <= now.toEpochMilli();
                boolean heldRetry = observed.status() == AuditOutboxStatus.RETRY_WAIT
                                && Set.of("AUDIT_CLASSIFICATION_UNKNOWN", "AUDIT_TRANSACTION_RESULT_UNKNOWN",
                                                "AUDIT_INTEGRITY_REVIEW_REQUIRED").contains(observed.lastErrorCode())
                                && observed.nextRetryAt() == null;
                if ((!expiredProcessing && !heldRetry) || observed.claimEpoch() < 0) {
                        return notEligible();
                }
                UpdateResult<Claim> result = claim(observed, workerId, now, false, true);
                if (result.outcome() != UpdateOutcome.APPLIED) {
                        return new UpdateResult<>(result.outcome(), null);
                }
                Claim claim = result.value();
                return new UpdateResult<>(UpdateOutcome.APPLIED,
                                new ReconciliationClaim(claim.ref(), claim.ownerId(), claim.epoch(), claim.leaseExpiresAt()));
        }

        /** A post-fence handoff; caller must have just verified absent Event and the exact previous cursor. */
        @Override
        public UpdateResult<Claim> authorizeReconciledDelivery(ReconciliationClaim claim, Instant timestamp, Instant now) {
                Objects.requireNonNull(claim, "claim must not be null");
                Objects.requireNonNull(timestamp, "timestamp must not be null");
                Objects.requireNonNull(now, "now must not be null");
                OutboxRef ref = claim.ref();
                final DynamoDbAuditReconciliationReader.Snapshot evidence;
                try {
                        evidence = readReconciliation(ref, timestamp);
                } catch (SdkException | IllegalStateException | IllegalArgumentException exception) {
                        return new UpdateResult<>(UpdateOutcome.OUTCOME_UNKNOWN, null);
                }
                AuditOutbox outbox = evidence.outbox().orElse(null);
                long previousSequence = ref.sequence() - 1L;
                long cursorSequence = evidence.cursor().map(AuditDeliveryCursor::lastDeliveredSequence).orElse(0L);
                if (evidence.event().isPresent() || outbox == null
                                || outbox.status() != AuditOutboxStatus.PROCESSING
                                || outbox.claimEpoch() != claim.epoch()
                                || !claim.ownerId().toString().equals(outbox.claimOwnerId())
                                || !ClaimPurpose.RECONCILIATION.name().equals(outbox.claimPurpose())
                                || outbox.eventSnapshot() == null
                                || AuditEventIntegrity.verify(outbox.eventSnapshot().event()) != com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification.VALID
                                || cursorSequence != previousSequence) {
                        return notEligible();
                }
                Map<String, String> names = baseNames();
                names.put("#status", "status");
                names.put("#owner", "claimOwnerId");
                names.put("#epoch", "claimEpoch");
                names.put("#lease", "leaseExpiresAtEpochMillis");
                names.put("#purpose", "claimPurpose");
                names.put("#updated", "updatedAt");
                Map<String, AttributeValue> values = baseValues(ref);
                values.put(":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()));
                values.put(":owner", DynamoDbAuditKeys.s(claim.ownerId().toString()));
                values.put(":epoch", DynamoDbAuditKeys.n(claim.epoch()));
                values.put(":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli()));
                values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
                values.put(":reconciliation", DynamoDbAuditKeys.s(ClaimPurpose.RECONCILIATION.name()));
                values.put(":delivery", DynamoDbAuditKeys.s(ClaimPurpose.DELIVERY.name()));
                values.put(":updated", DynamoDbAuditKeys.s(now.toString()));
                UpdateOutcome outcome = update(ref, names, values,
                                identityCondition(claim.ref()) + " AND #status = :processing AND #owner = :owner AND #epoch = :epoch"
                                                + " AND #lease = :lease AND #lease > :now AND #purpose = :reconciliation",
                                "SET #purpose = :delivery, #updated = :updated");
                return new UpdateResult<>(outcome, outcome == UpdateOutcome.APPLIED
                                ? new Claim(ref, claim.ownerId(), claim.epoch(), claim.leaseExpiresAt()) : null);
        }

        @Override
        public UpdateResult<Claim> heartbeat(Claim claim, Instant now) {
                Objects.requireNonNull(claim, "claim must not be null");
                Instant lease = renewedLease(claim.leaseExpiresAt(), now);
                if (lease == null) return notEligible();
                UpdateOutcome outcome = updateHeartbeat(claim.ref(), claim.ownerId(), claim.epoch(),
                                claim.leaseExpiresAt(), now, lease, ClaimPurpose.DELIVERY);
                return new UpdateResult<>(outcome, outcome == UpdateOutcome.APPLIED
                                ? new Claim(claim.ref(), claim.ownerId(), claim.epoch(), lease) : null);
        }

        @Override
        public UpdateResult<ReconciliationClaim> heartbeatReconciliation(ReconciliationClaim claim, Instant now) {
                Objects.requireNonNull(claim, "claim must not be null");
                Instant lease = renewedLease(claim.leaseExpiresAt(), now);
                if (lease == null) return notEligible();
                UpdateOutcome outcome = updateHeartbeat(claim.ref(), claim.ownerId(), claim.epoch(),
                                claim.leaseExpiresAt(), now, lease, ClaimPurpose.RECONCILIATION);
                return new UpdateResult<>(outcome, outcome == UpdateOutcome.APPLIED
                                ? new ReconciliationClaim(claim.ref(), claim.ownerId(), claim.epoch(), lease) : null);
        }

        private UpdateResult<Claim> claim(AuditOutbox observed, UUID workerId, Instant now,
                        boolean retry, boolean reconciliation) {
                long epoch = Math.addExact(observed.claimEpoch(), 1);
                Instant lease = newLease(now);
                OutboxRef ref = new OutboxRef(observed.userId(), observed.sequence(), observed.eventId(), observed.scope());
                Map<String, AttributeValue> item;
                try {
                        item = client.getItem(GetItemRequest.builder()
                                        .tableName(tableNames.coordinationTableName())
                                        .key(DynamoDbAuditKeys.outboxKey(ref.scope(), ref.userId(), ref.sequence(), ref.eventId()))
                                        .consistentRead(true).build()).item();
                } catch (SdkException exception) {
                        return new UpdateResult<>(UpdateOutcome.OUTCOME_UNKNOWN, null);
                }
                if (item.isEmpty()) return notEligible();
                AttributeValue observedPurpose = item.get("claimPurpose");
                boolean supportedPurpose = observedPurpose != null && observedPurpose.s() != null
                                && (ClaimPurpose.DELIVERY.name().equals(observedPurpose.s())
                                || ClaimPurpose.RECONCILIATION.name().equals(observedPurpose.s()));
                if (!supportedPurpose && (!reconciliation || observedPurpose != null)) {
                        return notEligible();
                }
                if (!reconciliation && observedPurpose != null
                                && ClaimPurpose.RECONCILIATION.name().equals(observedPurpose.s())) {
                        return notEligible();
                }
                Map<String, String> names = baseNames();
                Map<String, AttributeValue> values = baseValues(ref);
                names.put("#status", "status");
                names.put("#owner", "claimOwnerId");
                names.put("#epoch", "claimEpoch");
                names.put("#lease", "leaseExpiresAtEpochMillis");
                names.put("#attempt", "attemptCount");
                names.put("#updated", "updatedAt");
                names.put("#purpose", "claimPurpose");
                values.put(":status", DynamoDbAuditKeys.s(observed.status().name()));
                values.put(":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()));
                values.put(":oldEpoch", DynamoDbAuditKeys.n(observed.claimEpoch()));
                values.put(":epoch", DynamoDbAuditKeys.n(epoch));
                values.put(":attempt", DynamoDbAuditKeys.n(observed.attemptCount()));
                values.put(":owner", DynamoDbAuditKeys.s(workerId.toString()));
                values.put(":lease", DynamoDbAuditKeys.n(lease.toEpochMilli()));
                values.put(":updated", DynamoDbAuditKeys.s(now.toString()));
                values.put(":purpose", DynamoDbAuditKeys.s((reconciliation
                                ? ClaimPurpose.RECONCILIATION : ClaimPurpose.DELIVERY).name()));
                String condition = identityCondition(ref) + " AND #status = :status AND #epoch = :oldEpoch"
                                + " AND #attempt = :attempt"
                                + observedStringCondition("#owner", ":oldOwner", observed.claimOwnerId(), values)
                                + observedTimeCondition("#lease", ":oldLease", observed.leaseExpiresAt(), values)
                                + observedStringCondition("#purpose", ":oldPurpose",
                                                observedPurpose == null ? null : observedPurpose.s(), values);
                String update = "SET #status = :processing, #owner = :owner, #epoch = :epoch,"
                                + " #lease = :lease, #updated = :updated, #purpose = :purpose";
                if (reconciliation && observed.status() == AuditOutboxStatus.PROCESSING) {
                        values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
                        condition += " AND #lease <= :now";
                }
                if (reconciliation && observed.status() == AuditOutboxStatus.RETRY_WAIT) {
                        names.put("#error", "lastErrorCode");
                        names.put("#retryAt", "nextRetryAtEpochMillis");
                        values.put(":error", DynamoDbAuditKeys.s(observed.lastErrorCode()));
                        condition += " AND #error = :error AND attribute_not_exists(#retryAt)";
                }
                if (retry) {
                        names.put("#retryAt", "nextRetryAtEpochMillis");
                        names.put("#error", "lastErrorCode");
                        values.put(":retryAt", DynamoDbAuditKeys.n(observed.nextRetryAt().toEpochMilli()));
                        values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
                        values.put(":error", DynamoDbAuditKeys.s(observed.lastErrorCode()));
                        values.put(":maxAttempts", DynamoDbAuditKeys.n(5));
                        values.put(":nextAttempt", DynamoDbAuditKeys.n(observed.attemptCount() + 1));
                        condition += " AND #retryAt = :retryAt AND #retryAt <= :now AND #error = :error"
                                        + " AND #attempt < :maxAttempts";
                        update += ", #attempt = :nextAttempt";
                }
                UpdateOutcome outcome = update(ref, names, values, condition, update);
                return new UpdateResult<>(outcome, outcome == UpdateOutcome.APPLIED
                                ? new Claim(ref, workerId, epoch, lease) : null);
        }

        private UpdateOutcome updateHeartbeat(OutboxRef ref, UUID owner, long epoch,
                        Instant oldLease, Instant now, Instant lease, ClaimPurpose purpose) {
                requireRef(ref);
                Objects.requireNonNull(owner, "owner must not be null");
                if (epoch < 1) throw new IllegalArgumentException("epoch must be positive");
                Map<String, String> names = baseNames();
                names.put("#status", "status");
                names.put("#owner", "claimOwnerId");
                names.put("#epoch", "claimEpoch");
                names.put("#lease", "leaseExpiresAtEpochMillis");
                names.put("#updated", "updatedAt");
                names.put("#purpose", "claimPurpose");
                Map<String, AttributeValue> values = baseValues(ref);
                values.put(":processing", DynamoDbAuditKeys.s(AuditOutboxStatus.PROCESSING.name()));
                values.put(":owner", DynamoDbAuditKeys.s(owner.toString()));
                values.put(":epoch", DynamoDbAuditKeys.n(epoch));
                values.put(":oldLease", DynamoDbAuditKeys.n(oldLease.toEpochMilli()));
                values.put(":now", DynamoDbAuditKeys.n(now.toEpochMilli()));
                values.put(":lease", DynamoDbAuditKeys.n(lease.toEpochMilli()));
                values.put(":updated", DynamoDbAuditKeys.s(now.toString()));
                values.put(":purpose", DynamoDbAuditKeys.s(purpose.name()));
                return update(ref, names, values, identityCondition(ref)
                                                + " AND #status = :processing AND #owner = :owner AND #epoch = :epoch"
                                                + " AND #lease = :oldLease AND #lease > :now AND #purpose = :purpose",
                                "SET #lease = :lease, #updated = :updated");
        }

        private UpdateOutcome update(OutboxRef ref, Map<String, String> names,
                        Map<String, AttributeValue> values, String condition, String update) {
                UpdateItemRequest request = UpdateItemRequest.builder()
                                .tableName(tableNames.coordinationTableName())
                                .key(DynamoDbAuditKeys.outboxKey(ref.scope(), ref.userId(), ref.sequence(), ref.eventId()))
                                .conditionExpression(condition).updateExpression(update)
                                .expressionAttributeNames(names).expressionAttributeValues(values).build();
                try {
                        client.updateItem(request);
                        return UpdateOutcome.APPLIED;
                } catch (software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException exception) {
                        return UpdateOutcome.NOT_ELIGIBLE;
                } catch (SdkException exception) {
                        if (exception instanceof software.amazon.awssdk.services.dynamodb.model.DynamoDbException dynamo) {
                                String code = dynamo.awsErrorDetails() == null ? null : dynamo.awsErrorDetails().errorCode();
                                if ("AccessDeniedException".equals(code) || "ValidationException".equals(code)) throw exception;
                        }
                        if (exception instanceof software.amazon.awssdk.services.dynamodb.model.DynamoDbException dynamo
                                        && dynamo.statusCode() >= 400 && dynamo.statusCode() < 500
                                        && dynamo.statusCode() != 429) {
                                return UpdateOutcome.NOT_ELIGIBLE;
                        }
                        return UpdateOutcome.OUTCOME_UNKNOWN;
                }
        }

        private static Map<String, String> baseNames() {
                return new HashMap<>(Map.of("#pk", "pk", "#sk", "sk", "#user", "userId", "#scope", "scopeType",
                                "#sequence", "sequence", "#event", "eventId"));
        }

        private static Map<String, AttributeValue> baseValues(OutboxRef ref) {
                Map<String, AttributeValue> values = new HashMap<>();
                values.put(":scope", DynamoDbAuditKeys.s(ref.scope().name()));
                values.put(":sequence", DynamoDbAuditKeys.n(ref.sequence()));
                values.put(":event", DynamoDbAuditKeys.s(ref.eventId()));
                if (ref.userId() != null) values.put(":user", DynamoDbAuditKeys.s(ref.userId()));
                return values;
        }

        private static String identityCondition(OutboxRef ref) {
                String scopeCondition = ref.scope() == AuditScope.USER
                        ? "(attribute_not_exists(#scope) OR #scope = :scope) AND #user = :user"
                        : "#scope = :scope AND attribute_not_exists(#user)";
                return "attribute_exists(#pk) AND attribute_exists(#sk) AND " + scopeCondition
                                + " AND #sequence = :sequence AND #event = :event";
        }

        private static String observedStringCondition(String name, String key, String value,
                        Map<String, AttributeValue> values) {
                if (value == null) return " AND attribute_not_exists(" + name + ")";
                values.put(key, DynamoDbAuditKeys.s(value));
                return " AND " + name + " = " + key;
        }

        private static String observedTimeCondition(String name, String key, Instant value,
                        Map<String, AttributeValue> values) {
                if (value == null) return " AND attribute_not_exists(" + name + ")";
                values.put(key, DynamoDbAuditKeys.n(value.toEpochMilli()));
                return " AND " + name + " = " + key;
        }

        private static void requireObserved(AuditOutbox observed, UUID workerId, Instant now) {
                Objects.requireNonNull(observed, "observed must not be null");
                Objects.requireNonNull(workerId, "workerId must not be null");
                Objects.requireNonNull(now, "now must not be null");
                if (observed.claimEpoch() < 0) throw new IllegalArgumentException("negative claim epoch");
                requireRef(new OutboxRef(observed.userId(), observed.sequence(), observed.eventId(), observed.scope()));
        }

        private static void requireRef(OutboxRef ref) {
                Objects.requireNonNull(ref, "ref must not be null");
                if (ref.scope() == null || (ref.scope() == AuditScope.USER && (ref.userId() == null || ref.userId().isBlank()))
                                || (ref.scope() == AuditScope.SYSTEM && ref.userId() != null)
                                || ref.eventId() == null || ref.eventId().isBlank() || ref.sequence() < 1) {
                        throw new IllegalArgumentException("invalid outbox reference");
                }
        }

        private static Instant newLease(Instant now) {
                return Instant.ofEpochMilli(Math.addExact(now.toEpochMilli(), LEASE_MILLIS));
        }

        private static Instant renewedLease(Instant oldLease, Instant now) {
                Objects.requireNonNull(oldLease, "lease must not be null");
                Objects.requireNonNull(now, "now must not be null");
                Instant lease = newLease(now);
                return oldLease.toEpochMilli() > now.toEpochMilli() && lease.isAfter(oldLease) ? lease : null;
        }

        private static <T> UpdateResult<T> notEligible() {
                return new UpdateResult<>(UpdateOutcome.NOT_ELIGIBLE, null);
        }

    public TransactWriteItem sequenceUpdateAction(String userId, AuditSequence current) {
        Update update = Update.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(userId))
                .updateExpression("SET #lastSequence = :next, #version = :nextVersion")
                .conditionExpression("#lastSequence = :current AND #version = :version")
                .expressionAttributeNames(Map.of(
                        "#lastSequence", "lastSequence", "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":next", DynamoDbAuditKeys.n(current.nextSequence()),
                        ":nextVersion", DynamoDbAuditKeys.n(current.version() + 1),
                        ":current", DynamoDbAuditKeys.n(current.lastSequence()),
                        ":version", DynamoDbAuditKeys.n(current.version())))
                .build();
        return TransactWriteItem.builder().update(update).build();
    }

    public TransactWriteItem outboxPutAction(AuditOutbox outbox) {
        Put put = Put.builder()
                .tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(outbox))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        return TransactWriteItem.builder().put(put).build();
    }

    public Update cursorAdvanceUpdate(AuditDeliveryCursor current, long sequence) {
        AuditDeliveryCursor next = current.advance(sequence);
        return Update.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(current.userId()))
                .updateExpression("SET #lastDeliveredSequence = :next, #version = :nextVersion")
                .conditionExpression("#lastDeliveredSequence = :current AND #version = :version")
                .expressionAttributeNames(Map.of(
                        "#lastDeliveredSequence", "lastDeliveredSequence", "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":next", DynamoDbAuditKeys.n(sequence),
                        ":nextVersion", DynamoDbAuditKeys.n(next.version()),
                        ":current", DynamoDbAuditKeys.n(current.lastDeliveredSequence()),
                        ":version", DynamoDbAuditKeys.n(current.version())))
                .build();
    }

    public AuditSequence convergeSequenceAfterConflict(String userId) {
        return findSequence(userId).orElseThrow(() ->
                new IllegalStateException("Audit sequence is unavailable after transaction conflict"));
    }

    public TransactWriteItem sequenceCreateAction(String userId, long initialSequence) {
        if (initialSequence < 1) throw new IllegalArgumentException("initialSequence must be positive");
        AuditSequence sequence = new AuditSequence(userId, initialSequence, 1);
        Put put = Put.builder()
                .tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.sequenceItem(sequence))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        return TransactWriteItem.builder().put(put).build();
    }
}
