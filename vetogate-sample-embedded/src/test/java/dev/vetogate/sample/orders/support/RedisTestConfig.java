package dev.vetogate.sample.orders.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Shared Redis container for the embedded starter integration test.
 * <p>
 * The container stays running until JVM shutdown; {@code destroyMethod = ""} prevents a closing
 * test context from stopping it.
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

    @Bean(destroyMethod = "")
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return REDIS;
    }
}
