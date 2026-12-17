package dev.vetogate.gateway.support;

import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;

/**
 * Tüm entegrasyon test bağlamlarının paylaştığı tek PostgreSQL container'ı.
 * <p>
 * Container statiktir ve JVM kapanana kadar açık kalır; {@code destroyMethod = ""} ile
 * tek bir test bağlamı kapanırken container'ın durdurulması engellenir. Her test kendi
 * kayıtlarını oluşturur.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestConfig {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withCommand("postgres", "-c", "max_connections=300");

    static {
        POSTGRES.start();
    }

    /** Yeniden başlatma testi gibi manuel bağlam kuran testler için container erişimi. */
    public static PostgreSQLContainer container() {
        return POSTGRES;
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return POSTGRES;
    }
}
