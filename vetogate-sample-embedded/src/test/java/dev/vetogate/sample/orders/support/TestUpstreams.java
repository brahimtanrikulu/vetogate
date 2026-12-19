package dev.vetogate.sample.orders.support;

import dev.vetogate.demotools.payments.PaymentServerApplication;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts the demo payments MCP server in-process on a random port for integration tests. */
public final class TestUpstreams {

    /**
     * Demo payments does not require authentication or a database. Because the host and starter
     * bring security, OAuth2 resource server, JDBC, and Flyway onto the test classpath, those
     * auto-configurations are excluded and Vetogate itself is disabled.
     */
    private static final String EXCLUDED_AUTO_CONFIGS = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration";

    private TestUpstreams() {
    }

    public static ConfigurableApplicationContext startPayments() {
        return new SpringApplicationBuilder(PaymentServerApplication.class)
                .properties("spring.config.name=" + PaymentServerApplication.CONFIG_NAME)
                .run("--server.port=0", "--vetogate.enabled=false", "--spring.docker.compose.enabled=false",
                        EXCLUDED_AUTO_CONFIGS);
    }

    public static String url(ConfigurableApplicationContext app) {
        return "http://localhost:" + app.getEnvironment().getProperty("local.server.port") + "/mcp";
    }
}
