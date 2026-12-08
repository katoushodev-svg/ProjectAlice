package com.projectalice.backend.backup.cleanup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;

final class DynamoDbExportCleanupRepositoryTest {
    private final DynamoDbClient client = mock(DynamoDbClient.class);
    private final DynamoDbExportCleanupRepository repository =
            new DynamoDbExportCleanupRepository(client, "memory-table", "export-cleanup-table");
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final DistributedLockLease LEASE = new DistributedLockLease("owner", "worker",
            BigInteger.TEN, NOW.plusSeconds(60), DistributedLockLease.Priority.RECOVERY);

    @Test void enqueueActionsAtomicallyIncludeDedicatedJobDueAndCryptoReservationParticipants() {
        List<TransactWriteItem> actions = repository.enqueueActions("owner", "6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", 7,
                "4d82c12d-6a39-4df2-9c18-8dd3c431f823.alice-export", "dek-reference", NOW);
        assertEquals(3, actions.size());
        assertEquals("export-cleanup-table", actions.get(0).put().tableName());
        assertEquals("EXPORT_ARTIFACT_CLEANUP_JOB", actions.get(0).put().item().get("itemType").s());
        assertEquals("export-cleanup-table", actions.get(1).put().tableName());
        assertEquals("EXPORT_ARTIFACT_CLEANUP_DUE", actions.get(1).put().item().get("itemType").s());
        assertEquals("memory-table", actions.get(2).update().tableName());
        assertEquals("leaseEpoch", actions.get(2).update().expressionAttributeNames().get("#epoch"));
        assertEquals("7", actions.get(2).update().expressionAttributeValues().get(":epoch").n());
    }

    @Test void finalizeTransactionFencesJobAndCryptoEpochAndReleasesOnlyWithBothResults() {
        ExportCleanupJob job = new ExportCleanupJob("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", "owner", 7, "artifact", "dek",
                true, true, false, NOW, 0, "worker", "10", LEASE.expiresAt(), 4);
        repository.complete(job, LEASE, NOW);
        ArgumentCaptor<TransactWriteItemsRequest> captor = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(captor.capture());
        var tx = captor.getValue().transactItems();
        assertEquals(4, tx.size());
        assertEquals("fencingToken", tx.get(0).conditionCheck().expressionAttributeNames().get("#fence"));
        assertEquals("archiveDeleted", tx.get(1).update().expressionAttributeNames().get("#archive"));
        assertEquals("dekDestroyed", tx.get(1).update().expressionAttributeNames().get("#dek"));
        assertEquals("leaseEpoch", tx.get(3).update().expressionAttributeNames().get("#epoch"));
        assertEquals("7", tx.get(3).update().expressionAttributeValues().get(":epoch").n());
    }

    @Test void finalizeRefusesIncompleteCleanupBeforeWritingAnything() {
        ExportCleanupJob job = new ExportCleanupJob("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", "owner", 7, "artifact", "dek",
                true, false, false, NOW, 0, "worker", "10", LEASE.expiresAt(), 4);
        assertThrows(IllegalStateException.class, () -> repository.complete(job, LEASE, NOW));
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test void claimAcceptsDueJobAndFencesAgainstConcurrentReclaim() {
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(jobItem(NOW.minusSeconds(1))).build());
        assertTrue(repository.claim("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", LEASE, NOW).isPresent());
        ArgumentCaptor<TransactWriteItemsRequest> captor = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(captor.capture());
        var update = captor.getValue().transactItems().get(1).update();
        assertTrue(update.conditionExpression().contains("#due <= :now"));
        assertTrue(update.conditionExpression().contains("attribute_not_exists(#lease) OR #lease <= :now"));
        assertFalse(update.conditionExpression().contains("#owner = :owner AND #fence = :fence"));
    }

    @Test void claimDoesNotAttemptFutureJob() {
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(jobItem(NOW.plusSeconds(1))).build());
        assertTrue(repository.claim("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", LEASE, NOW).isEmpty());
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    private static Map<String, AttributeValue> jobItem(Instant due) {
        return Map.ofEntries(
                Map.entry("itemType", s("EXPORT_ARTIFACT_CLEANUP_JOB")),
                Map.entry("operationId", s("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe")),
                Map.entry("userId", s("owner")), Map.entry("cryptoEpoch", n(7)),
                Map.entry("artifactLocator", s("artifact")), Map.entry("dekReference", s("dek")),
                Map.entry("archiveDeleted", s("false")), Map.entry("dekDestroyed", s("false")),
                Map.entry("complete", s("false")), Map.entry("dueAtEpochMillis", n(due.toEpochMilli())),
                Map.entry("retryCount", n(0)), Map.entry("version", n(1)));
    }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
