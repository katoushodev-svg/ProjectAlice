package com.projectalice.backend.security.administration;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.io.PrintWriter;
import java.util.List;
import java.util.Objects;
import java.util.Scanner;

/** Small interactive command parser. The bearer token is never accepted as an argument. */
public final class DeviceCredentialAdminCommand {
    private final DeviceCredentialLocalAdministration administration;

    public DeviceCredentialAdminCommand(DeviceCredentialLocalAdministration administration) {
        this.administration = Objects.requireNonNull(administration);
    }

    public int run(String[] args, Scanner input, PrintWriter output, PrintWriter error) {
        try {
            if (args.length == 2 && "issue".equals(args[0])) {
                showIssued(administration.issue(args[1]), output);
            } else if (args.length == 1 && "list".equals(args[0])) {
                showDevices(administration.listActive(), output);
            } else if (args.length == 2 && "rotate".equals(args[0])) {
                showIssued(administration.rotate(new DeviceId(args[1])), output);
            } else if (args.length == 2 && "revoke".equals(args[0])) {
                DeviceId id = new DeviceId(args[1]);
                if (!confirm(input, output, "REVOKE " + id.value())) return refusal(error);
                administration.revoke(id);
                output.println("Device revoked: " + id.value()); output.flush();
            } else if (args.length == 2 && "recover".equals(args[0])) {
                if (!confirm(input, output, "RECOVER ALL")) return refusal(error);
                showIssued(administration.recover(args[1]), output);
            } else {
                usage(error); return 2;
            }
            return 0;
        } catch (RuntimeException failure) {
            // Do not print exception details: providers and AWS SDK exceptions may contain configuration data.
            error.println("Device credential administration failed."); error.flush();
            return 1;
        }
    }

    private static boolean confirm(Scanner input, PrintWriter output, String expected) {
        output.println("Type exactly [" + expected + "] to continue:"); output.flush();
        return input.hasNextLine() && expected.equals(input.nextLine());
    }

    private static int refusal(PrintWriter error) {
        error.println("Operation cancelled."); error.flush(); return 1;
    }

    private static void showIssued(IssuedAllowedDeviceCredential issued, PrintWriter output) {
        output.println("Device ID: " + issued.device().deviceId().value());
        output.println("Credential Version: " + issued.device().credentialVersion().value());
        output.println("Credential (copy now; shown once): " + issued.token());
        output.flush();
    }

    private static void showDevices(List<AllowedDeviceCredential> devices, PrintWriter output) {
        output.println("Active devices: " + devices.size());
        for (AllowedDeviceCredential device : devices) {
            output.printf("%s  %s  version=%d  created=%s%n", device.deviceId().value(), device.displayName(),
                    device.credentialVersion().value(), device.createdAt());
        }
        output.flush();
    }

    private static void usage(PrintWriter error) {
        error.println("Usage: device-credential-admin <issue NAME|list|rotate DEVICE_ID|revoke DEVICE_ID|recover NAME>");
        error.println("revoke requires typing: REVOKE <DEVICE_ID>; recover requires typing: RECOVER ALL");
        error.flush();
    }
}
