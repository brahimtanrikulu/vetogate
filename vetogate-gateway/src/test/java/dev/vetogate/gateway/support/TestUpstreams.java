package dev.vetogate.gateway.support;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import dev.vetogate.fakedb.FakeDbApplication;
import dev.vetogate.fakepayments.FakePaymentsApplication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Testlerdeki sahte upstream'ler.
 * <ul>
 * <li>fake-payments: aynı JVM'de, HTTP üzerinden.</li>
 * <li>fake-db: gateway'in alt süreç olarak başlattığı ayrı bir JVM, stdio üzerinden.</li>
 * </ul>
 */
public final class TestUpstreams {

    /**
     * Sahte sunucular kimlik ve veritabanı istemez. Testte gateway'in güvenlik, JDBC ve
     * Flyway kütüphaneleri aynı classpath'te olduğu için onların otomatik yapılandırması kapatılır.
     */
    public static final String NO_SECURITY = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration";

    public static final String NO_DOCKER_COMPOSE = "--spring.docker.compose.enabled=false";

    private TestUpstreams() {
    }

    /** fake-payments'ı rastgele portta başlatır; gelen korelasyon başlıklarını kaydeder. */
    public static ConfigurableApplicationContext startPayments() {
        return new SpringApplicationBuilder(FakePaymentsApplication.class, HeaderRecorder.class)
                .properties("spring.config.name=" + FakePaymentsApplication.CONFIG_NAME)
                .run("--server.port=0", NO_SECURITY, NO_DOCKER_COMPOSE);
    }

    public static String url(ConfigurableApplicationContext app) {
        return "http://localhost:" + app.getEnvironment().getProperty("local.server.port") + "/mcp";
    }

    /** fake-db'yi stdio modunda başlatan komut: bu JVM'in java'sı ve classpath'i. */
    public static String javaCommand() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    public static List<String> fakeDbStdioArgs() {
        return List.of("-cp", System.getProperty("java.class.path"), FakeDbApplication.class.getName(),
                "--spring.profiles.active=stdio", NO_SECURITY, NO_DOCKER_COMPOSE);
    }

    /** Upstream'e gelen {@code X-Correlation-Id} değerleri. */
    public static final class SeenCorrelationIds {

        private final List<String> values = new CopyOnWriteArrayList<>();

        public List<String> values() {
            return List.copyOf(values);
        }

        void add(String value) {
            values.add(value);
        }
    }

    /** Bilerek {@code @Configuration} değil: gateway testinin bileşen taramasına girmez. */
    static class HeaderRecorder {

        @Bean
        SeenCorrelationIds seenCorrelationIds() {
            return new SeenCorrelationIds();
        }

        @Bean
        OncePerRequestFilter correlationRecorder(SeenCorrelationIds seen) {
            return new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                        FilterChain chain) throws ServletException, IOException {
                    String id = request.getHeader("X-Correlation-Id");
                    if (id != null) {
                        seen.add(id);
                    }
                    chain.doFilter(request, response);
                }
            };
        }
    }
}
