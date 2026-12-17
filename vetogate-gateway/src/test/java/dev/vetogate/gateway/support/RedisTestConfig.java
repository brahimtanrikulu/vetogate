package dev.vetogate.gateway.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Single Redis container shared across all integration test contexts.
 * <p>
 * The container is static and stays running until JVM shutdown; {@code destroyMethod = ""}
 * prevents a closing test context from stopping it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisTestConfig {

    private static final int REDIS_PORT = 6379;

    @SuppressWarnings("resource")
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
            .withExposedPorts(REDIS_PORT);

    static {
        REDIS.start();
    }

    /** Container accessor for tests that spin up manual contexts. */
    public static GenericContainer<?> container() {
        return REDIS;
    }

    public static String host() {
        return REDIS.getHost();
    }

    public static int port() {
        return REDIS.getMappedPort(REDIS_PORT);
    }

    @Bean(destroyMethod = "")
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return REDIS;
    }
}
