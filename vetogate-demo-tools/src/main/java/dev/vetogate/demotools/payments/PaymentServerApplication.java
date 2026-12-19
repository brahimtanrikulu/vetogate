package dev.vetogate.demotools.payments;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Demo payments MCP server for demos and tests (MCP 2026-07-28).
 * Configuration lives in {@code demo-payments.yml}; the name is kept separate so it does not
 * pick up the gateway's {@code application.yml} when running on the same classpath.
 */
@SpringBootApplication
public class PaymentServerApplication {

    public static final String CONFIG_NAME = "demo-payments";

    public static void main(String[] args) {
        start(args);
    }

    public static ConfigurableApplicationContext start(String... args) {
        return new SpringApplicationBuilder(PaymentServerApplication.class)
                .properties("spring.config.name=" + CONFIG_NAME)
                .run(args);
    }
}
