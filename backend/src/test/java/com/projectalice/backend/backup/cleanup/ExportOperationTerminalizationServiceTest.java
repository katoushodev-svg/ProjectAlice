package com.projectalice.backend.backup.cleanup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationStatus;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

final class ExportOperationTerminalizationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final String OPERATION_ID = "6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe";
    private static final DistributedLockLease LEASE = new DistributedLockLease("owner", "worker",
            BigInteger.TEN, NOW.plusSeconds(60), DistributedLockLease.Priority.NORMAL);

    @Test void terminalOperationAndCleanupActionsArePassedToOneRepositoryTransaction() {
        OperationRepository operations = mock(OperationRepository.class);
        ExportCleanupRepository cleanup = mock(ExportCleanupRepository.class);
        Operation operation = processingOperation();
        var action = TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName("cleanup")
                .key(java.util.Map.of("pk", AttributeValue.builder().s("job").build(),
                        "sk", AttributeValue.builder().s("JOB").build()))
                .conditionExpression("attribute_exists(pk)").build()).build();
        var sessionAction = TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName("memory")
                .key(java.util.Map.of("pk", AttributeValue.builder().s("download-session").build(),
                        "sk", AttributeValue.builder().s("STATE").build()))
                .conditionExpression("#result = :success")
                .expressionAttributeNames(java.util.Map.of("#result", "transferResult"))
                .expressionAttributeValues(java.util.Map.of(":success", AttributeValue.builder().s("SUCCEEDED").build()))
                .build()).build();
        Instant terminalAt = NOW.plusSeconds(1);
        when(cleanup.enqueueActions(eq("owner"), eq(OPERATION_ID), eq(7L), eq("artifact"), eq("dek"), eq(terminalAt)))
                .thenReturn(List.of(action));
        when(operations.persistChange(eq(operation), any(OperationChange.class), eq(LEASE), eq(terminalAt), anyList()))
                .thenAnswer(call -> call.getArgument(1));

        OperationChange saved = new ExportOperationTerminalizationService(operations, cleanup,
                Clock.fixed(NOW, ZoneOffset.UTC)).finish(operation, LEASE,
                new ExportOperationTerminalizationService.DownloadResult(true, true, false),
                List.of(sessionAction), 7, "artifact", "dek");

        assertEquals(OperationStatus.SUCCESS, saved.operation().status());
        ArgumentCaptor<List<TransactWriteItem>> actions = ArgumentCaptor.forClass(List.class);
        verify(operations).persistChange(eq(operation), any(OperationChange.class), eq(LEASE), eq(terminalAt), actions.capture());
        assertEquals(List.of(sessionAction, action), actions.getValue());
    }

    @Test void incompleteDownloadCannotBeTerminalizedAsSuccess() {
        assertThrows(IllegalArgumentException.class,
                () -> new ExportOperationTerminalizationService.DownloadResult(true, false, false));
    }

    private static Operation processingOperation() {
        var created = Operation.create(new com.projectalice.backend.operation.domain.OperationId(OPERATION_ID),
                "owner", "MEMORY_EXPORT", "correlation", NOW).operation();
        return created.beginProcessing(NOW.plusSeconds(1)).operation();
    }
}
