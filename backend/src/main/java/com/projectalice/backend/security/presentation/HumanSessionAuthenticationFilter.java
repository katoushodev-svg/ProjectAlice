package com.projectalice.backend.security.presentation;

import com.projectalice.backend.conversation.presentation.RequestIdFilter;
import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Session boundary for Phase 2 USER APIs. Existing loopback Phase 1 calls remain supported. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public final class HumanSessionAuthenticationFilter extends OncePerRequestFilter {
    public static final String OWNER_ATTRIBUTE = HumanSessionAuthenticationFilter.class.getName() + ".owner";
    private final HumanSessionService sessions;
    public HumanSessionAuthenticationFilter(HumanSessionService sessions) { this.sessions = sessions; }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.equals("/api/v1/security/sessions") || path.startsWith("/api/v1/security/sessions/")) return true;
        return !(path.equals("/api/v1/conversation") || path.startsWith("/api/v1/conversation/")
                || path.equals("/api/v1/memory-preferences") || path.startsWith("/api/v1/memory-preferences/")
                || path.equals("/api/v1/memory-backups/export") || path.startsWith("/api/v1/operations/"));
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String sessionAuthorization = request.getHeader(HumanSessionController.SESSION_HEADER);
        boolean loopback = isLoopback(request.getRemoteAddr());
        boolean phaseTwoOperation = request.getRequestURI().equals("/api/v1/memory-backups/export")
                || request.getRequestURI().startsWith("/api/v1/operations/");
        if (loopback && !phaseTwoOperation && (sessionAuthorization == null || sessionAuthorization.isBlank())) {
            chain.doFilter(request, response);
            return;
        }
        String sessionToken = bearer(sessionAuthorization);
        if (sessionToken == null) { problem(response, request, false); return; }
        final com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository.AuthenticatedOwner owner;
        try { owner = sessions.authenticate(sessionToken); }
        catch (SecurityAuthorityException unavailable) {
            problem(response, request, true);
            return;
        }
        if (owner == null) {
            problem(response, request, false); return;
        }
        request.setAttribute(OWNER_ATTRIBUTE, owner);
        chain.doFilter(request, response);
    }

    private static boolean isLoopback(String address) {
        return "127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address);
    }

    private static String bearer(String value) {
        return value != null && value.matches("Bearer [A-Za-z0-9_-]{43}") ? value.substring(7) : null;
    }

    static void problem(HttpServletResponse response, HttpServletRequest request, boolean unavailable) throws IOException {
        int status = unavailable ? 503 : 401;
        String code = unavailable ? "SECURITY_AUTHORITY_5030" : "SECURITY_AUTHENTICATION_4010";
        String detail = unavailable ? "認証情報を確認できません。時間をおいて再試行してください。"
                : "有効なSessionが必要です。";
        Object id = request.getAttribute(RequestIdFilter.ATTRIBUTE);
        String requestId = id == null ? java.util.UUID.randomUUID().toString() : id.toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "urn:project-alice:problem:" + code.toLowerCase().replace('_', '-'));
        body.put("title", unavailable ? "Service unavailable" : "Authentication required");
        body.put("status", status); body.put("detail", detail); body.put("code", code); body.put("requestId", requestId);
        body.put("retryable", unavailable);
        body.put("recoveryAction", unavailable ? "RETRY_LATER" : "REAUTHENTICATE");
        response.setStatus(status); response.setContentType("application/problem+json"); response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store"); response.setHeader("X-Request-Id", requestId);
        response.getWriter().write(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body));
    }
}
