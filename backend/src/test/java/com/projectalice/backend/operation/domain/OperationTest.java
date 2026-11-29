package com.projectalice.backend.operation.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class OperationTest {

    private static final Instant CREATED = Instant.parse("2026-10-01T00:00:00Z");
    private static final OperationId ID = new OperationId("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void createInitializesPendingVersionAndCreationHistory() {
        OperationChange created = create();

        assertEquals(OperationStatus.PENDING, created.operation().status());
        assertEquals(1, created.operation().version());
        assertEquals(0, created.history().fromVersion());
        assertEquals(1, created.history().toVersion());
        assertEquals(OperationHistory.EventType.CREATED, created.history().eventType());
        assertNull(created.operation().startedAt());
        assertNull(created.operation().expiresAt());
    }

    @Test
    void initialStartDoesNotCountAsRetryAndKeepsStartedAtAcrossRetries() {
        Operation started = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation();

        assertEquals(0, started.automaticRetryCount());
        assertEquals(CREATED.plusSeconds(1), started.startedAt());

        Operation failed = started.fail(OperationFailureType.TEMPORARY, "TEMP", CREATED.plusSeconds(2), "test").operation();
        Operation retried = failed.retry(OperationRetryKind.AUTOMATIC, CREATED.plusSeconds(3)).operation();

        assertEquals(1, retried.automaticRetryCount());
        assertEquals(0, retried.manualRetryCount());
        assertEquals(CREATED.plusSeconds(1), retried.startedAt());
        assertEquals(CREATED.plusSeconds(3), retried.lastRetryAt());
        assertNull(retried.failureType());
        assertNull(retried.failureCode());
    }

    @Test
    void automaticRetryStopsAtFiveWhileManualCountIsIndependentAndUnboundedByPolicy() {
        Operation operation = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation();
        for (int i = 0; i < Operation.MAX_AUTOMATIC_RETRIES; i++) {
            Instant failedAt = CREATED.plusSeconds(2L + i * 2L);
            operation = operation.fail(OperationFailureType.TEMPORARY, "TEMP", failedAt, "retryable").operation();
            operation = operation.retry(OperationRetryKind.AUTOMATIC, failedAt.plusSeconds(1)).operation();
        }
        operation = operation.fail(OperationFailureType.TEMPORARY, "TEMP", CREATED.plusSeconds(20), "retryable").operation();

        assertEquals(5, operation.automaticRetryCount());
        Operation atRetryLimit = operation;
        assertThrows(IllegalStateException.class,
                () -> atRetryLimit.retry(OperationRetryKind.AUTOMATIC, CREATED.plusSeconds(21)));
        Operation manual = operation.retry(OperationRetryKind.MANUAL, CREATED.plusSeconds(21)).operation();
        assertEquals(5, manual.automaticRetryCount());
        assertEquals(1, manual.manualRetryCount());
    }

    @Test
    void permanentFailureIsTerminalAndCannotRetry() {
        Operation failed = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation()
                .fail(OperationFailureType.PERMANENT, "INVALID", CREATED.plusSeconds(2), "permanent").operation();

        assertTrue(failed.status().isTerminal(failed.failureType()));
        assertEquals(CREATED.plusSeconds(2), failed.terminalAt());
        assertEquals(CREATED.plusSeconds(2).plus(Operation.TERMINAL_RETENTION), failed.expiresAt());
        assertThrows(IllegalStateException.class,
                () -> failed.retry(OperationRetryKind.MANUAL, CREATED.plusSeconds(3)));
    }

    @Test
    void allowedTransitionsAndTerminalTransitionsAreEnforced() {
        Operation processing = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation();
        Operation unknown = processing.markUnknown(CREATED.plusSeconds(2), "uncertain", "recovery-1").operation();
        Operation success = unknown.succeed(CREATED.plusSeconds(3), "confirmed").operation();

        assertEquals(OperationStatus.SUCCESS, success.status());
        assertEquals(4, success.version());
        assertThrows(IllegalStateException.class, () -> success.markUnknown(CREATED.plusSeconds(4), "late", null));
        assertThrows(IllegalStateException.class, () -> create().operation().succeed(CREATED.plusSeconds(1), "bad"));
    }

    @Test
    void partialSuccessCanResumeAndRecordsDistinctHistoryAndVersion() {
        Operation partial = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation()
                .markPartialSuccess(CREATED.plusSeconds(2), "some-units-done").operation();

        OperationChange resumed = partial.retry(OperationRetryKind.AUTOMATIC, CREATED.plusSeconds(3));
        assertEquals(OperationStatus.PROCESSING, resumed.operation().status());
        assertEquals(1, resumed.operation().automaticRetryCount());
        assertEquals(OperationStatus.PARTIAL_SUCCESS, resumed.history().fromStatus());
        assertEquals(3, resumed.history().fromVersion());
        assertEquals(4, resumed.history().toVersion());
    }

    @Test
    void pendingCancellationCompletesImmediatelyAndIsTerminal() {
        Operation cancelled = create().operation().cancelPending(CREATED.plusSeconds(1), "user-1").operation();

        assertEquals(OperationStatus.CANCELLED, cancelled.status());
        assertTrue(cancelled.cancellationRequested());
        assertEquals("user-1", cancelled.cancellationRequestedBy());
        assertNull(cancelled.startedAt());
        assertThrows(IllegalStateException.class, () -> cancelled.beginProcessing(CREATED.plusSeconds(2)));
    }

    @Test
    void processingCancellationRequiresSafeStopAndTimeoutBecomesUnknown() {
        Operation processing = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation();
        Operation requested = processing.requestCancellation(CREATED.plusSeconds(2), "owner", false).operation();

        assertEquals(OperationStatus.PROCESSING, requested.status());
        assertTrue(requested.cancellationRequested());
        assertThrows(IllegalStateException.class,
                () -> requested.confirmCancellation(CREATED.plusSeconds(3), false, false, null));
        Operation safelyCancelled = requested.confirmCancellation(
                CREATED.plusSeconds(3), true, false, null).operation();
        assertEquals(OperationStatus.CANCELLED, safelyCancelled.status());
        assertThrows(IllegalStateException.class,
                () -> requested.markUnknownAfterCancellationTimeout(CREATED.plusSeconds(61), "recovery-1"));

        Operation unknown = requested.markUnknownAfterCancellationTimeout(CREATED.plusSeconds(62), "recovery-1").operation();
        assertEquals(OperationStatus.UNKNOWN, unknown.status());
        assertThrows(IllegalStateException.class,
                () -> unknown.confirmCancellation(CREATED.plusSeconds(63), true, false, "recovery-1"));
        Operation cancelled = unknown.confirmCancellation(CREATED.plusSeconds(63), true, true, "recovery-1").operation();
        assertEquals(OperationStatus.CANCELLED, cancelled.status());
    }

    @Test
    void recoveryInProgressRejectsCancellationRequest() {
        Operation processing = create().operation().beginProcessing(CREATED.plusSeconds(1)).operation();
        assertThrows(IllegalStateException.class,
                () -> processing.requestCancellation(CREATED.plusSeconds(2), "admin", true));
        assertFalse(processing.cancellationRequested());
    }

    @Test
    void historyIsSeparateAppendOnlySnapshotAndEveryMutationAdvancesVersion() {
        Operation created = create().operation();
        OperationChange started = created.beginProcessing(CREATED.plusSeconds(1));
        OperationChange failed = started.operation().fail(
                OperationFailureType.TEMPORARY, "TEMP", CREATED.plusSeconds(2), "retry");

        assertEquals(OperationHistory.EventType.STARTED, started.history().eventType());
        assertEquals(OperationStatus.PENDING, started.history().fromStatus());
        assertEquals(OperationStatus.PROCESSING, started.history().toStatus());
        assertEquals(OperationFailureType.TEMPORARY, failed.history().failureType());
        assertEquals(2, failed.history().fromVersion());
        assertEquals(3, failed.history().toVersion());
        assertNotEquals(started.history().eventId(), failed.history().eventId());
        assertEquals(1, created.version());
        assertEquals(3, failed.operation().version());
        assertNotEquals(created, failed.operation());
    }

    @Test
    void reconstitutionRejectsInvalidFailureTerminalAndRetryData() {
        assertThrows(IllegalArgumentException.class, () -> Operation.reconstitute(ID, "u", "type", "corr",
                OperationStatus.PROCESSING, OperationFailureType.PERMANENT, 2,
                CREATED, CREATED, CREATED, null, 0, 0, null, null, null,
                false, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> Operation.reconstitute(ID, "u", "type", "corr",
                OperationStatus.FAILED, null, 2, CREATED, CREATED, CREATED, null,
                0, 0, null, null, null, false, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> Operation.reconstitute(ID, "u", "type", "corr",
                OperationStatus.PENDING, null, 1, CREATED, CREATED, null, null,
                6, 0, CREATED, null, null, false, null, null, null));
    }

    @Test
    void operationHasNoLockOrCheckpointAuthorityAndVersionOverflowIsRejected() {
        Operation operation = create().operation();
        assertEquals(1, operation.version());
        assertFalse(Arrays.stream(Operation.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getName)
                .anyMatch(name -> name.toLowerCase().contains("fencing")
                        || name.toLowerCase().contains("ownerid")
                        || name.toLowerCase().contains("checkpoint")));
        Operation maxVersion = Operation.reconstitute(ID, "u", "type", "corr",
                OperationStatus.PENDING, null, Long.MAX_VALUE, CREATED, CREATED, null,
                null, 0, 0, null, null, null, false, null, null, null);
        assertThrows(IllegalStateException.class, () -> maxVersion.beginProcessing(CREATED.plusSeconds(1)));
    }

    private OperationChange create() {
        return Operation.create(ID, "user-1", "MEMORY_EXPORT", "corr-1", CREATED);
    }
}
