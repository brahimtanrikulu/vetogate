package dev.vetogate.gateway.support;

import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Single PostgreSQL container shared across all integration test contexts.
 * <p>
 * The container is static and stays running until JVM shutdown; {@code destroyMethod = ""}
 * prevents a closing test context from stopping it. Each test creates its own records.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestConfig {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withCommand("postgres", "-c", "max_connections=300");

    static {
        POSTGRES.start();
    }

    /** Container accessor for tests that spin up manual contexts (e.g., restart tests). */
    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return POSTGRES;
    }
}
