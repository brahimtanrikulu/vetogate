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
 * Fake upstreams for tests.
 * <ul>
 * <li>fake-payments: in the same JVM, over HTTP.</li>
 * <li>fake-db: in a separate JVM spawned by the gateway as a child process, over stdio.</li>
 * </ul>
 */
public final class TestUpstreams {

    /**
     * Fake servers do not require authentication, a database, or the Vetogate gateway itself.
     * Because the starter's security, JDBC, and Vetogate auto-configurations share the test
     * classpath, they are excluded here (Spring Boot's {@code FlywayAutoConfiguration} is no longer
     * on the gateway classpath; excluding a missing class by name is harmless).
     */
    public static final String NO_SECURITY = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration,"
            + "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration,"
            + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration,"
            + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
            + "dev.vetogate.gateway.autoconfigure.VetogateAutoConfiguration";

    public static final String NO_VETOGATE = "--vetogate.enabled=false";

    public static final String NO_DOCKER_COMPOSE = "--spring.docker.compose.enabled=false";

    /** Keeps the fake upstreams from pushing OTLP metrics to localhost:4318 during tests. */
    public static final String NO_OTLP = "--management.otlp.metrics.export.enabled=false";

    private TestUpstreams() {
    }

    /** Starts fake-payments on a random port and records incoming correlation headers. */
    public static ConfigurableApplicationContext startPayments() {
        return new SpringApplicationBuilder(FakePaymentsApplication.class, HeaderRecorder.class)
                .properties("spring.config.name=" + FakePaymentsApplication.CONFIG_NAME)
                .run("--server.port=0", NO_SECURITY, NO_VETOGATE, NO_DOCKER_COMPOSE, NO_OTLP);
    }

    /** Starts fake-db on a random port over HTTP and records incoming correlation headers. */
    public static ConfigurableApplicationContext startDb() {
        return new SpringApplicationBuilder(FakeDbApplication.class, HeaderRecorder.class)
                .properties("spring.config.name=" + FakeDbApplication.CONFIG_NAME)
                .run("--server.port=0", NO_SECURITY, NO_VETOGATE, NO_DOCKER_COMPOSE, NO_OTLP);
    }

    public static String url(ConfigurableApplicationContext app) {
        return "http://localhost:" + app.getEnvironment().getProperty("local.server.port") + "/mcp";
    }

    /** Command to launch fake-db in stdio mode using the current JVM's java executable and classpath. */
    public static String javaCommand() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    public static List<String> fakeDbStdioArgs() {
        return List.of("-cp", System.getProperty("java.class.path"), FakeDbApplication.class.getName(),
                "--spring.profiles.active=stdio", NO_SECURITY, NO_VETOGATE, NO_DOCKER_COMPOSE, NO_OTLP);
    }

    /** {@code X-Correlation-Id} values received by the upstream. */
    public static final class SeenCorrelationIds {

        private final List<String> values = new CopyOnWriteArrayList<>();

        public List<String> values() {
            return List.copyOf(values);
        }

        void add(String value) {
            values.add(value);
        }
    }

    /** {@code traceparent} headers received by a test upstream, in arrival order. */
    public static final class SeenTraceParents {

        private final List<String> values = new CopyOnWriteArrayList<>();

        public List<String> values() {
            return List.copyOf(values);
        }

        void add(String value) {
            values.add(value);
        }
    }

    /** Intentionally not annotated with {@code @Configuration} so gateway component scanning ignores it. */
    static class HeaderRecorder {

        @Bean
        SeenCorrelationIds seenCorrelationIds() {
            return new SeenCorrelationIds();
        }

        @Bean
        SeenTraceParents seenTraceParents() {
            return new SeenTraceParents();
        }

        @Bean
        OncePerRequestFilter correlationRecorder(SeenCorrelationIds seen, SeenTraceParents traceParents) {
            return new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                        FilterChain chain) throws ServletException, IOException {
                    String id = request.getHeader("X-Correlation-Id");
                    if (id != null) {
                        seen.add(id);
                    }
                    String traceParent = request.getHeader("traceparent");
                    if (traceParent != null) {
                        traceParents.add(traceParent);
                    }
                    chain.doFilter(request, response);
                }
            };
        }
    }
}
