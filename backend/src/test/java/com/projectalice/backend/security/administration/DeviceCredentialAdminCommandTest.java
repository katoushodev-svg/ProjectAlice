package com.projectalice.backend.security.administration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Scanner;
import org.junit.jupiter.api.Test;

class DeviceCredentialAdminCommandTest {
    private final DeviceCredentialLocalAdministration administration = mock(DeviceCredentialLocalAdministration.class);
    private final DeviceCredentialAdminCommand command = new DeviceCredentialAdminCommand(administration);

    @Test
    void issuePrintsOneTimeToken() {
        when(administration.issue("Mac mini")).thenReturn(issued("secret-token"));
        StringWriter out = new StringWriter();
        assertEquals(0, command.run(new String[] {"issue", "Mac mini"}, new Scanner(""), writer(out), writer(new StringWriter())));
        assertTrue(out.toString().contains("Credential (copy now; shown once): secret-token"));
        verify(administration).issue("Mac mini");
    }

    @Test
    void listDoesNotExposeCredentialOrDigest() {
        when(administration.listActive()).thenReturn(List.of(device()));
        StringWriter out = new StringWriter();
        assertEquals(0, command.run(new String[] {"list"}, new Scanner(""), writer(out), writer(new StringWriter())));
        assertTrue(out.toString().contains("Mac mini"));
        assertFalse(out.toString().contains("secret-token"));
        assertFalse(out.toString().contains("digest"));
    }

    @Test
    void revokeRequiresExactInteractiveConfirmation() {
        DeviceId id = DeviceId.generate();
        assertEquals(1, command.run(new String[] {"revoke", id.value()}, new Scanner("no\n"),
                writer(new StringWriter()), writer(new StringWriter())));
        verify(administration, org.mockito.Mockito.never()).revoke(id);
        assertEquals(0, command.run(new String[] {"revoke", id.value()}, new Scanner("REVOKE " + id.value() + "\n"),
                writer(new StringWriter()), writer(new StringWriter())));
        verify(administration).revoke(id);
    }

    @Test
    void recoveryRequiresExplicitLocalConfirmation() {
        when(administration.recover("new Mac")).thenReturn(issued("new-token"));
        assertEquals(1, command.run(new String[] {"recover", "new Mac"}, new Scanner("RECOVER\n"),
                writer(new StringWriter()), writer(new StringWriter())));
        assertEquals(0, command.run(new String[] {"recover", "new Mac"}, new Scanner("RECOVER ALL\n"),
                writer(new StringWriter()), writer(new StringWriter())));
        verify(administration).recover("new Mac");
    }

    private static PrintWriter writer(StringWriter output) { return new PrintWriter(output, true); }
    private static IssuedAllowedDeviceCredential issued(String token) {
        return new IssuedAllowedDeviceCredential(device(), token);
    }
    private static AllowedDeviceCredential device() {
        return new AllowedDeviceCredential(DeviceId.generate(), "Mac mini", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), Instant.parse("2026-01-01T00:00:00Z"), null, null);
    }
}
