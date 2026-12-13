package com.projectalice.backend.security.presentation;

import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import com.projectalice.backend.security.domain.IssuedHumanSession;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Session issuance and revocation endpoints; neither endpoint accepts a client-selected OWNER. */
@RestController
@RequestMapping("/api/v1/security/sessions")
public final class HumanSessionController {
    public static final String SESSION_HEADER = "X-Alice-Human-Session";
    private final HumanSessionService sessions;
    public HumanSessionController(HumanSessionService sessions) { this.sessions = sessions; }

    @PostMapping
    public ResponseEntity<Map<String, Object>> issue(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        String deviceToken = bearer(authorization);
        if (deviceToken == null) throw new DeviceAuthenticationRequiredException();
        IssuedHumanSession issued;
        try { issued = sessions.issue(deviceToken); }
        catch (HumanSessionService.DeviceAuthenticationException invalid) {
            throw new DeviceAuthenticationRequiredException();
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).cacheControl(org.springframework.http.CacheControl.noStore())
                .header("X-Request-Id", requestId(request))
                .body(Map.of("sessionId", issued.sessionId(), "token", issued.token(), "expiresAt", issued.expiresAt().toString()));
    }

    @DeleteMapping("/current")
    public ResponseEntity<Void> revoke(
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionAuthorization,
            HttpServletRequest request) {
        String token = bearer(sessionAuthorization);
        if (token == null) throw new HumanSessionService.SessionAuthenticationException();
        try { sessions.revoke(token, null, false); }
        catch (HumanSessionService.SessionAuthenticationException invalid) { throw invalid; }
        catch (SecurityAuthorityException unavailable) { throw unavailable; }
        return ResponseEntity.noContent().header("X-Request-Id", requestId(request)).cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    private static String bearer(String value) {
        if (value == null || !value.matches("Bearer [A-Za-z0-9_-]{43}")) return null;
        return value.substring(7);
    }
    private static String requestId(HttpServletRequest request) {
        Object id = request.getAttribute(com.projectalice.backend.conversation.presentation.RequestIdFilter.ATTRIBUTE);
        return id == null ? java.util.UUID.randomUUID().toString() : id.toString();
    }

    public static final class DeviceAuthenticationRequiredException extends RuntimeException {}
}
