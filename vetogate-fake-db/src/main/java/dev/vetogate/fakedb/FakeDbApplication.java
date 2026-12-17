package dev.vetogate.fakedb;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Demo ve testler için sahte müşteri veritabanı MCP sunucusu (MCP 2026-07-28).
 * <p>
 * Varsayılan olarak HTTP'de (8082) çalışır. {@code stdio} profiliyle standart
 * giriş/çıkış üzerinden konuşur; gateway onu alt süreç olarak başlatır.
 */
@SpringBootApplication
public class FakeDbApplication {

    public static final String CONFIG_NAME = "fake-db";

    public static void main(String[] args) {
        ConfigurableApplicationContext app = start(args);
        if (app.getEnvironment().getProperty("spring.ai.mcp.server.stdio", Boolean.class, false)) {
            // stdio modunda süreç keep-alive ile açık kalır; onu başlatan süreç bitince kapanır.
            ProcessHandle.current().parent().ifPresent(parent ->
                    parent.onExit().thenRun(() -> System.exit(SpringApplication.exit(app))));
        }
    }

    public static ConfigurableApplicationContext start(String... args) {
        return new SpringApplicationBuilder(FakeDbApplication.class)
                .properties("spring.config.name=" + CONFIG_NAME)
                .run(args);
    }
}
