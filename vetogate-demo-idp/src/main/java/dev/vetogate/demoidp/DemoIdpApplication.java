package dev.vetogate.demoidp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Local-only demo OIDC identity provider built with Spring Authorization Server.
 * <p>
 * All users, client secrets, and signing keys are public/ephemeral demo values;
 * NEVER use this application in production.
 */
@SpringBootApplication
public class DemoIdpApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoIdpApplication.class, args);
    }
}
