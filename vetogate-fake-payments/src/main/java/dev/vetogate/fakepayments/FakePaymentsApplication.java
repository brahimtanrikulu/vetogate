package dev.vetogate.fakepayments;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Demo ve testler için sahte ödeme MCP sunucusu (MCP 2026-07-28).
 * Yapılandırma {@code fake-payments.yml} dosyasındadır; gateway ile aynı classpath'te
 * çalışırken onun {@code application.yml} dosyasını okumasın diye ad ayrıdır.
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
