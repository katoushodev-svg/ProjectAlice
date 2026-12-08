package com.projectalice.backend.operation.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.projectalice.backend.operation.application.idempotency.GenericOperationDigestSecretProvider;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.recovery.application.DistributedLockService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class OperationIntakeServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private final OperationRepository repository = mock(OperationRepository.class);
    private final DistributedLockService locks = mock(DistributedLockService.class);
    private final OperationIntakeService service = new OperationIntakeService(repository, locks,
            new GenericOperationDigestSecretProvider() {
                @Override public String activeVersion() { return "active-v1"; }
                @Override public javax.crypto.SecretKey secretFor(String version) {
                    assertEquals("saved-v1", version);
                    return new SecretKeySpec(new byte[32], "HmacSHA256");
                }
            }, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test void replayUsesBindingSecretVersionAndReturnsExistingOperation() {
        String id = "550e8400-e29b-41d4-a716-446655440000";
        String digest = "c991b8a3590b6cfce474b733389cd383e97220ccc8d3671995399a6cb0528a7c";
        when(repository.findBinding("owner", id)).thenReturn(Optional.of(new OperationRepository.BindingSnapshot(
                "550e8400-e29b-41d4-a716-446655440001", "MEMORY_EXPORT", digest, 1, 1, "saved-v1",
                NOW.plusSeconds(60), false)));
        Operation operation = Operation.create(new OperationId("550e8400-e29b-41d4-a716-446655440001"), "owner",
                "MEMORY_EXPORT", "corr", NOW).operation();
        when(repository.find(new OperationId(operation.operationId().value()), "owner")).thenReturn(Optional.of(operation));

        var result = service.export("owner", "corr", id, Map.of("passphrase", "longenough-passphrase"));
        assertTrue(result.replayed());
        assertEquals(operation.operationId(), result.operation().operationId());
        verify(repository, never()).create(any(), anyString(), anyString(), any(), any(), any());
        verifyNoInteractions(locks);
    }

    @Test void sameKeyWithDifferentPassphraseConflicts() {
        String id = "550e8400-e29b-41d4-a716-446655440000";
        when(repository.findBinding("owner", id)).thenReturn(Optional.of(new OperationRepository.BindingSnapshot(
                "550e8400-e29b-41d4-a716-446655440001", "MEMORY_EXPORT", "0".repeat(64), 1, 1, "saved-v1",
                NOW.plusSeconds(60), false)));
        assertThrows(OperationRepository.IdempotencyConflictException.class,
                () -> service.export("owner", "corr", id, Map.of("passphrase", "different-passphrase")));
        verify(repository, never()).create(any(), anyString(), anyString(), any(), any(), any());
    }
}
