package com.projectalice.backend.operation.presentation;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.projectalice.backend.operation.application.OperationIntakeService;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import com.projectalice.backend.security.presentation.HumanSessionAuthenticationFilter;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OperationIntakeControllerTest {
    @Test void exportUsesSessionOwnerAndReturnsAcceptedOperation() throws Exception {
        OperationIntakeService intake = mock(OperationIntakeService.class);
        var operation = Operation.create(OperationId.generate(), "550e8400-e29b-41d4-a716-446655440000",
                "MEMORY_EXPORT", "request-id", Instant.parse("2026-12-08T00:00:00Z")).operation();
        when(intake.export(anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(new OperationRepository.CreateResult(operation, false));
        var owner = mock(DynamoDbSecurityIdentityRepository.AuthenticatedOwner.class);
        when(owner.userId()).thenReturn(operation.userId());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new OperationIntakeController(intake)).build();

        mvc.perform(post("/api/v1/memory-backups/export")
                        .header("Idempotency-Key", "550e8400-e29b-41d4-a716-446655440000")
                        .requestAttr(HumanSessionAuthenticationFilter.OWNER_ATTRIBUTE, owner)
                        .contentType("application/json")
                        .content("{\"passphrase\":\"longenough-passphrase\"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/api/v1/operations/")))
                .andExpect(jsonPath("$.operationId").value(operation.operationId().value()))
                .andExpect(jsonPath("$.status").value("PENDING"));
        verify(intake).export(eq(operation.userId()), anyString(),
                eq("550e8400-e29b-41d4-a716-446655440000"), anyMap());
    }
}
