package dev.vetogate.gateway.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Tüm entegrasyon test bağlamlarının paylaştığı tek Redis container'ı.
 * <p>
 * Container statiktir ve JVM kapanana kadar açık kalır; {@code destroyMethod = ""} ile
 * tek bir test bağlamı kapanırken container'ın durdurulması engellenir.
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

    /** Manuel bağlam kuran testler için container erişimi. */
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
