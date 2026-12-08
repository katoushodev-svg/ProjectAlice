package com.projectalice.backend.security.presentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.security.application.HumanSessionService;
import com.projectalice.backend.security.domain.IssuedHumanSession;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class HumanSessionControllerTest {
    @Test
    void issueUsesDeviceBearerAndReturnsSessionTokenOnceWithoutUserIdInput() {
        HumanSessionService sessions = mock(HumanSessionService.class);
        when(sessions.issue("D".repeat(43))).thenReturn(new IssuedHumanSession("session-id", "S".repeat(43),
                Instant.parse("2026-12-06T12:00:00Z")));
        var controller = new HumanSessionController(sessions);
        MockHttpServletRequest request = new MockHttpServletRequest();
        var response = controller.issue("Bearer " + "D".repeat(43), request);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("S".repeat(43), response.getBody().get("token"));
        assertFalse(response.getBody().containsKey("userId"));
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        verify(sessions).issue("D".repeat(43));
    }

    @Test
    void revokeUsesPresentedSessionAndReturnsNoContent() {
        HumanSessionService sessions = mock(HumanSessionService.class);
        var controller = new HumanSessionController(sessions);
        var response = controller.revoke("Bearer " + "S".repeat(43), new MockHttpServletRequest());
        assertEquals(204, response.getStatusCode().value());
        verify(sessions).revoke("S".repeat(43), null, false);
    }
}
