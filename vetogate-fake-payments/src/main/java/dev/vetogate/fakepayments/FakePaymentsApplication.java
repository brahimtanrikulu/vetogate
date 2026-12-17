package dev.vetogate.fakepayments;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Fake payments MCP server for demos and tests (MCP 2026-07-28).
 * Configuration lives in {@code fake-payments.yml}; the name is kept separate so it does not
 * pick up the gateway's {@code application.yml} when running on the same classpath.
 */
@SpringBootApplication
public class FakePaymentsApplication {

    public static final String CONFIG_NAME = "fake-payments";

    public static void main(String[] args) {
        start(args);
    }

    public static ConfigurableApplicationContext start(String... args) {
        return new SpringApplicationBuilder(FakePaymentsApplication.class)
                .properties("spring.config.name=" + CONFIG_NAME)
                .run(args);
    }
}
