package com.projectalice.backend.audit.infrastructure;

import com.projectalice.backend.audit.application.AuditOutboxWorker;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditMapper;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Adapter for DynamoDB Streams INSERT records for the audit coordination table.
 * The event source must deliver the stream's NEW_IMAGE view. This adapter never
 * performs a claim or delivery itself; it delegates to the same worker path used
 * by polling.
 */
public final class AuditOutboxStreamsConsumer {
    private static final Logger LOGGER = LoggerFactory.getLogger(AuditOutboxStreamsConsumer.class);

    private final AuditOutboxWorker worker;

    public AuditOutboxStreamsConsumer(AuditOutboxWorker worker) {
        this.worker = Objects.requireNonNull(worker, "worker must not be null");
    }

    /** Empty means the stream record is intentionally ignored (MODIFY/REMOVE/non-outbox INSERT). */
    public Optional<UpdateOutcome> processRecord(String eventName,
            Map<String, AttributeValue> newImage, Instant now) {
        Objects.requireNonNull(eventName, "eventName must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (!"INSERT".equals(eventName)) return Optional.empty();

        try {
            if (newImage == null || newImage.isEmpty()) {
                throw new IllegalArgumentException("DynamoDB Streams INSERT has no NewImage");
            }
            AttributeValue itemType = newImage.get("itemType");
            if (itemType == null || !"AUDIT_OUTBOX".equals(itemType.s())) return Optional.empty();
            AuditOutbox candidate = DynamoDbAuditMapper.toOutbox(newImage);
            UpdateOutcome outcome = worker.processCandidate(candidate, now);
            LOGGER.info("Audit Outbox stream INSERT processed; eventId={}, sequence={}, outcome={}",
                    candidate.eventId(), candidate.sequence(), outcome);
            return Optional.of(outcome);
        } catch (RuntimeException exception) {
            // Propagate so the stream event source can retry or report a partial batch failure.
            // Do not log NewImage because it contains the audit payload.
            LOGGER.error("Audit Outbox stream INSERT failed; eventId={}, sequence={}",
                    stringValue(newImage, "eventId"), numberValue(newImage, "sequence"), exception);
            throw exception;
        }
    }

    private static String stringValue(Map<String, AttributeValue> image, String name) {
        if (image == null) return "unknown";
        AttributeValue value = image.get(name);
        return value == null || value.s() == null ? "unknown" : value.s();
    }

    private static String numberValue(Map<String, AttributeValue> image, String name) {
        if (image == null) return "unknown";
        AttributeValue value = image.get(name);
        return value == null || value.n() == null ? "unknown" : value.n();
    }
}
