package com.projectalice.backend.conversation.presentation;

import com.projectalice.backend.conversation.application.model.ConversationSendException;
import com.projectalice.backend.conversation.application.model.InvalidCursorException;
import com.projectalice.backend.memory.application.InvalidRegisterIdempotencyKeyException;
import com.projectalice.backend.memory.application.RegisterMemoryIdempotencyKeyRequiredException;
import com.projectalice.backend.memory.application.InvalidRegisterMemoryRequestException;
import com.projectalice.backend.memory.application.RegisterIdempotencyUnavailableException;
import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import com.projectalice.backend.security.presentation.HumanSessionController;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public final class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    @ExceptionHandler({HumanSessionController.DeviceAuthenticationRequiredException.class,
            HumanSessionService.SessionAuthenticationException.class})
    ResponseEntity<Map<String,Object>> authenticationRequired(RuntimeException exception, HttpServletRequest request) {
        boolean device = exception instanceof HumanSessionController.DeviceAuthenticationRequiredException;
        int status = 401;
        String code = device ? "DEVICE_AUTHENTICATION_REQUIRED" : "SECURITY_AUTHENTICATION_4010";
        String detail = device ? "登録済み端末のCredentialが必要です。" : "有効なSessionが必要です。";
        var response = securityProblem(status, code, detail, request, false,
                device ? "REAUTHENTICATE_DEVICE" : "REAUTHENTICATE");
        if (device) response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"alice-local\"");
        return response;
    }

    @ExceptionHandler(SecurityAuthorityException.class)
    ResponseEntity<Map<String,Object>> securityAuthorityUnavailable(SecurityAuthorityException exception,
            HttpServletRequest request) {
        return securityProblem(503, "SECURITY_AUTHORITY_5030", "認証情報を確認できません。時間をおいて再試行してください。",
                request, true, "RETRY_LATER");
    }

    @ExceptionHandler(DynamoDbSecurityIdentityRepository.SessionLimitReachedException.class)
    ResponseEntity<Map<String,Object>> sessionLimitReached(
            DynamoDbSecurityIdentityRepository.SessionLimitReachedException exception, HttpServletRequest request) {
        return securityProblem(409, "SESSION_LIMIT_REACHED", "有効なSession数が上限に達しています。",
                request, false, "REVOKE_SESSION");
    }

    private static ResponseEntity<Map<String,Object>> securityProblem(int status, String code, String detail,
            HttpServletRequest request, boolean retryable, String recoveryAction) {
        String id = requestId(request);
        Map<String,Object> body = problem(status, code, detail, id);
        body.put("retryable", retryable); body.put("recoveryAction", recoveryAction);
        HttpHeaders headers = new HttpHeaders(); headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store"); headers.set("X-Request-Id", id);
        return new ResponseEntity<>(body, headers, HttpStatusCode.valueOf(status));
    }

    @ExceptionHandler(ConversationSendException.class)
    ResponseEntity<Map<String,Object>> sendProblem(ConversationSendException exception, HttpServletRequest request) {
        String id = requestId(request);
        Map<String,Object> body = problem(exception.status(), exception.code(), exception.getMessage(), id);
        if (exception.fieldError() != null) body.put("errors", java.util.List.of(exception.fieldError()));
        HttpHeaders headers = new HttpHeaders(); headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store"); headers.set("X-Request-Id", id);
        if ("REQUEST_IN_PROGRESS".equals(exception.code())) headers.set("Retry-After", "2");
        return new ResponseEntity<>(body, headers, HttpStatusCode.valueOf(exception.status()));
    }

    @ExceptionHandler(InvalidCursorException.class)
    ResponseEntity<Map<String,Object>> invalidCursor(InvalidCursorException exception,HttpServletRequest request) {
        String id=requestId(request); Map<String,Object> body=problem(400,"INVALID_CURSOR","Cursorが不正または解釈できません。",id);
        HttpHeaders headers=new HttpHeaders(); headers.setContentType(MediaType.parseMediaType("application/problem+json")); headers.setCacheControl("no-store"); headers.set("X-Request-Id",id);
        return new ResponseEntity<>(body,headers,HttpStatusCode.valueOf(400));
    }

    @ExceptionHandler({InvalidRegisterIdempotencyKeyException.class,
            RegisterMemoryIdempotencyKeyRequiredException.class, InvalidRegisterMemoryRequestException.class})
    ResponseEntity<Map<String,Object>> invalidRegisterRequest(RuntimeException exception,
            HttpServletRequest request) {
        String code = exception instanceof RegisterMemoryIdempotencyKeyRequiredException
                ? "IDEMPOTENCY_KEY_REQUIRED"
                : exception instanceof InvalidRegisterIdempotencyKeyException
                        ? "INVALID_IDEMPOTENCY_KEY" : "VALIDATION_ERROR";
        int status = 400;
        String id = requestId(request);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store");
        headers.set("X-Request-Id", id);
        return new ResponseEntity<>(problem(status, code, "登録Requestを確認してください。", id), headers,
                HttpStatusCode.valueOf(status));
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.idempotency.IdempotencyKeyV4.InvalidKeyException.class)
    ResponseEntity<Map<String,Object>> invalidGenericIdempotencyKey(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(400, "INVALID_IDEMPOTENCY_KEY", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.idempotency.MemoryExportRequestDigest.InvalidExportRequestException.class)
    ResponseEntity<Map<String,Object>> invalidExportRequest(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(400, "VALIDATION_ERROR", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.idempotency.MemoryExportRequestDigest.RequestTooLargeException.class)
    ResponseEntity<Map<String,Object>> exportRequestTooLarge(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(413, "PAYLOAD_TOO_LARGE", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.idempotency.MemoryExportRequestDigest.DigestUnavailableException.class)
    ResponseEntity<Map<String,Object>> operationDigestUnavailable(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(503, "IDEMPOTENCY_SERVICE_UNAVAILABLE", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.port.OperationRepository.LegacyBindingConflictException.class)
    ResponseEntity<Map<String,Object>> legacyBindingConflict(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(409, "IDEMPOTENCY_BINDING_LEGACY_CONFLICT", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.port.OperationRepository.IdempotencyConflictException.class)
    ResponseEntity<Map<String,Object>> idempotencyConflict(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(409, "IDEMPOTENCY_KEY_CONFLICT", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.OperationIntakeService.UnsupportedIdempotencyVersionException.class)
    ResponseEntity<Map<String,Object>> unsupportedIdempotencyVersion(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(422, "UNSUPPORTED_VERSION_COMBINATION", request);
    }

    @ExceptionHandler({com.projectalice.backend.operation.application.OperationIntakeService.OperationLockUnavailableException.class,
            com.projectalice.backend.operation.application.OperationIntakeService.OperationPersistenceUnavailableException.class})
    ResponseEntity<Map<String,Object>> operationUnavailable(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(503, "OPERATION_SERVICE_UNAVAILABLE", request);
    }

    @ExceptionHandler(com.projectalice.backend.operation.application.OperationIntakeService.OperationNotFoundException.class)
    ResponseEntity<Map<String,Object>> operationNotFound(RuntimeException exception, HttpServletRequest request) {
        return operationProblem(404, "OPERATION_NOT_FOUND", request);
    }

    private static ResponseEntity<Map<String,Object>> operationProblem(int status, String code, HttpServletRequest request) {
        String id = requestId(request);
        Map<String,Object> body = problem(status, code, "Operation Requestを処理できませんでした。", id);
        HttpHeaders headers = new HttpHeaders(); headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store"); headers.set("X-Request-Id", id);
        return new ResponseEntity<>(body, headers, HttpStatusCode.valueOf(status));
    }

    @ExceptionHandler(RegisterIdempotencyUnavailableException.class)
    ResponseEntity<Map<String,Object>> registerIdempotencyUnavailable(
            RegisterIdempotencyUnavailableException exception, HttpServletRequest request) {
        String id = requestId(request);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store");
        headers.set("X-Request-Id", id);
        return new ResponseEntity<>(problem(503, "SERVICE_UNAVAILABLE",
                "登録の再試行安全性を確保できません。時間をおいて再試行してください。", id), headers,
                HttpStatusCode.valueOf(503));
    }

    @Override protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Throwable cause = ex;
        while (cause != null) {
            if (cause instanceof PayloadTooLargeIOException)
                return mapped(413, "PAYLOAD_TOO_LARGE", "Request Bodyが上限を超えています。", request);
            cause = cause.getCause();
        }
        return mapped(400, "MALFORMED_REQUEST", "JSON Requestを読み取れませんでした。", request);
    }
    @Override protected ResponseEntity<Object> handleHttpMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return mapped(415, "UNSUPPORTED_MEDIA_TYPE", "Content-Typeはapplication/jsonで指定してください。", request);
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String,Object>> unexpected(Exception ex, HttpServletRequest request) {
        String id = requestId(request);
        Map<String,Object> body = problem(500,"INTERNAL_ERROR","処理中に予期しないエラーが発生しました。",id);
        HttpHeaders headers = new HttpHeaders(); headers.setContentType(MediaType.parseMediaType("application/problem+json"));
        headers.setCacheControl("no-store"); headers.set("X-Request-Id",id);
        return new ResponseEntity<>(body,headers,HttpStatusCode.valueOf(500));
    }

    private ResponseEntity<Object> mapped(int status,String code,String detail,WebRequest request) {
        HttpServletRequest servlet = ((org.springframework.web.context.request.ServletWebRequest)request).getRequest();
        HttpHeaders h = new HttpHeaders(); h.setContentType(MediaType.parseMediaType("application/problem+json")); h.setCacheControl("no-store"); h.set("X-Request-Id",requestId(servlet));
        return new ResponseEntity<>(problem(status,code,detail,requestId(servlet)),h,HttpStatusCode.valueOf(status));
    }
    private static Map<String,Object> problem(int status,String code,String detail,String id) {
        Map<String,Object> body=new LinkedHashMap<>(); body.put("type","urn:project-alice:problem:"+code.toLowerCase().replace('_','-'));
        body.put("title", title(code)); body.put("status",status); body.put("detail",detail); body.put("code",code); body.put("requestId",id); return body;
    }
    private static String title(String code) { return switch(code) {
        case "SECURITY_AUTHENTICATION_4010" -> "Authentication required";
        case "SECURITY_AUTHORITY_5030" -> "Security authority unavailable";
        case "DEVICE_AUTHENTICATION_REQUIRED" -> "Device authentication required";
        case "SESSION_LIMIT_REACHED" -> "Session limit reached";
        case "VALIDATION_ERROR", "MALFORMED_REQUEST", "INVALID_IDEMPOTENCY_KEY", "IDEMPOTENCY_KEY_REQUIRED" -> "Validation failed";
        case "CONVERSATION_NOT_FOUND" -> "Conversation not found";
        case "NOT_ACCEPTABLE" -> "Not acceptable"; case "UNSUPPORTED_MEDIA_TYPE" -> "Unsupported media type";
        case "CONVERSATION_BUSY" -> "Conversation is busy"; case "REQUEST_IN_PROGRESS" -> "Request in progress";
        case "IDEMPOTENCY_KEY_CONFLICT" -> "Idempotency key conflict";
        case "PRECONDITION_REQUIRED" -> "Precondition required";
        case "PRECONDITION_FAILED" -> "Precondition failed";
        case "SERVICE_UNAVAILABLE" -> "Service unavailable";
        default -> "Internal error";
    }; }
    private static String requestId(HttpServletRequest request) {
        Object id=request.getAttribute(RequestIdFilter.ATTRIBUTE); return id == null ? java.util.UUID.randomUUID().toString() : id.toString();
    }
}
