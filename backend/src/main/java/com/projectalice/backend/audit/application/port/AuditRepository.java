package com.projectalice.backend.audit.application.port;

import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditSequence;
import java.util.List;
import java.util.Optional;

public interface AuditRepository {
    Optional<AuditSequence> findSequence(String userId);
    Optional<AuditOutbox> findOutbox(String userId, long sequence, String eventId);
    Optional<AuditDeliveryCursor> findCursor(String userId);
    Optional<AuditEvent> findEvent(String userId, java.time.Instant timestamp, String eventId);
    boolean saveEventIfAbsent(AuditEvent event);

    record OpaquePageCursor(String value) {}
    record OutboxPage(List<AuditOutbox> items, OpaquePageCursor nextCursor) {}

    OutboxPage pageOutboxShard(int shard, int limit, OpaquePageCursor cursor);
}
