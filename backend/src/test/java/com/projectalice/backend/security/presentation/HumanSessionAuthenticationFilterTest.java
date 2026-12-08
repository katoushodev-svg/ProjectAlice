package com.projectalice.backend.security.presentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class HumanSessionAuthenticationFilterTest {
    @Test
    void loopbackPhaseOneRequestWithoutSessionRemainsAllowed() throws Exception {
        HumanSessionService sessions = mock(HumanSessionService.class);
        var filter = new HumanSessionAuthenticationFilter(sessions);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/conversation/messages");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean continued = new AtomicBoolean();
        filter.doFilter(request, response, (req, res) -> continued.set(true));
        assertTrue(continued.get());
        verify(sessions, org.mockito.Mockito.never()).authenticateRequest(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void remoteRequestIsAuthenticatedBeforeTheChainCanReadBody() throws Exception {
        HumanSessionService sessions = mock(HumanSessionService.class);
        var owner = mock(DynamoDbSecurityIdentityRepository.AuthenticatedOwner.class);
        when(sessions.authenticate("A".repeat(43))).thenReturn(owner);
        var filter = new HumanSessionAuthenticationFilter(sessions);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/conversation/messages");
        request.setRemoteAddr("192.0.2.7");
        request.addHeader(HumanSessionController.SESSION_HEADER, "Bearer " + "A".repeat(43));
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            verify(sessions).authenticate("A".repeat(43));
            assertTrue(req.getInputStream().read() >= 0);
        });
        assertEquals(200, response.getStatus());
        assertEquals(owner, request.getAttribute(HumanSessionAuthenticationFilter.OWNER_ATTRIBUTE));
        org.mockito.Mockito.verify(sessions, org.mockito.Mockito.never()).authenticateDevice(
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void remoteInvalidSessionUsesProblemDetailsWithoutEchoingToken() throws Exception {
        HumanSessionService sessions = mock(HumanSessionService.class);
        when(sessions.authenticate("B".repeat(43))).thenReturn(null);
        var filter = new HumanSessionAuthenticationFilter(sessions);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/conversation");
        request.setRemoteAddr("192.0.2.8");
        request.addHeader(HumanSessionController.SESSION_HEADER, "Bearer " + "B".repeat(43));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> { throw new AssertionError("must not continue"); });
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/problem+json"));
        assertTrue(response.getContentAsString().contains("SECURITY_AUTHENTICATION_4010"));
        assertFalse(response.getContentAsString().contains("B".repeat(43)));
    }
}
