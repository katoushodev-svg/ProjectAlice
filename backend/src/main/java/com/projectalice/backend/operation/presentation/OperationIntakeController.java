package com.projectalice.backend.operation.presentation;

import com.projectalice.backend.conversation.presentation.RequestIdFilter;
import com.projectalice.backend.operation.application.OperationIntakeService;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import com.projectalice.backend.security.presentation.HumanSessionAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** Narrow Phase 2 Operation acceptance and status API. */
@RestController
@RequestMapping("/api/v1")
public final class OperationIntakeController {
    private final OperationIntakeService intake;
    public OperationIntakeController(OperationIntakeService intake) { this.intake = intake; }

    @PostMapping("/memory-backups/export")
    public ResponseEntity<Map<String, Object>> export(@RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        var owner = owner(request);
        Object requestId = request.getAttribute(RequestIdFilter.ATTRIBUTE);
        String correlationId = requestId == null ? java.util.UUID.randomUUID().toString() : requestId.toString();
        OperationRepository.CreateResult result = intake.export(owner.userId(), correlationId, key, body);
        Operation operation = result.operation();
        return ResponseEntity.accepted()
                .location(ServletUriComponentsBuilder.fromCurrentContextPath()
                        .path("/api/v1/operations/{id}").buildAndExpand(operation.operationId().value()).toUri())
                .header("Cache-Control", "no-store")
                .body(operation(operation, result.replayed()));
    }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String operationId, HttpServletRequest request) {
        Operation operation = intake.get(owner(request).userId(), operationId);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(operation(operation, false));
    }

    private static DynamoDbSecurityIdentityRepository.AuthenticatedOwner owner(HttpServletRequest request) {
        Object value = request.getAttribute(HumanSessionAuthenticationFilter.OWNER_ATTRIBUTE);
        if (!(value instanceof DynamoDbSecurityIdentityRepository.AuthenticatedOwner owner))
            throw new com.projectalice.backend.security.application.HumanSessionService.SessionAuthenticationException();
        return owner;
    }

    private static Map<String, Object> operation(Operation operation, boolean replayed) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operationId", operation.operationId().value());
        body.put("operationType", operation.operationType());
        body.put("status", operation.status().name());
        body.put("createdAt", operation.createdAt().toString());
        body.put("replayed", replayed);
        return body;
    }
}
