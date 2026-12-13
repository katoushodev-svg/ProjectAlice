package com.projectalice.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ProjectAliceApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "device-credential-admin".equals(args[0])) {
            int exitCode = com.projectalice.backend.security.administration.DeviceCredentialAdminApplication.run(
                    java.util.Arrays.copyOfRange(args, 1, args.length));
            if (exitCode != 0) System.exit(exitCode);
            return;
        }
        SpringApplication.run(ProjectAliceApplication.class, args);
    }
}
