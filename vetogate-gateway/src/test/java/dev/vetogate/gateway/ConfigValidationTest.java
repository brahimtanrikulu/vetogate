package dev.vetogate.gateway;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.config.RequiredSettings;
import dev.vetogate.gateway.security.AgentIdentityProperties;
import dev.vetogate.gateway.upstream.UpstreamProperties;
import dev.vetogate.gateway.upstream.UpstreamProperties.Upstream;
import org.junit.jupiter.api.Test;

import org.springframework.mock.env.MockEnvironment;

/** Yanlış yapılandırma uygulamayı başlatmamalı. */
class ConfigValidationTest {

    private static final Upstream HTTP = new Upstream(URI.create("http://localhost:8081/mcp"), null, null, null);

    private static final Upstream STDIO = new Upstream(null, "java", List.of("-jar", "db.jar"), null);

    @Test
    void httpAndStdioUpstreamsAreAccepted() {
        assertThatCode(() -> new UpstreamProperties(Map.of("payments", HTTP, "db", STDIO)))
                .doesNotThrowAnyException();
    }

    @Test
    void upstreamNeedsExactlyOneTransport() {
        var both = new Upstream(URI.create("http://localhost/mcp"), "java", null, null);
        var neither = new Upstream(null, null, null, null);

        assertThatThrownBy(() -> new UpstreamProperties(Map.of("x", both))).hasMessageContaining("tam olarak biri");
        assertThatThrownBy(() -> new UpstreamProperties(Map.of("x", neither))).hasMessageContaining("tam olarak biri");
    }

    @Test
    void upstreamNameCannotBreakNamespace() {
        for (String bad : List.of("pay.ments", "Payments", "1db", "", "a".repeat(33))) {
            assertThatThrownBy(() -> new UpstreamProperties(Map.of(bad, HTTP)))
                    .as(bad)
                    .hasMessageContaining("Geçersiz upstream adı");
        }
    }

    @Test
    void onlyHttpUrlsAreAccepted() {
        var file = new Upstream(URI.create("file:///etc/passwd"), null, null, null);

        assertThatThrownBy(() -> new UpstreamProperties(Map.of("x", file))).hasMessageContaining("http");
    }

    @Test
    void requestStateSecretIsRequired() {
        assertThatThrownBy(() -> new RequiredSettings(new MockEnvironment()))
                .hasMessageContaining("request-state-secret");
        assertThatCode(() -> new RequiredSettings(new MockEnvironment()
                .withProperty("spring.ai.mcp.server.modern.request-state-secret", "x".repeat(32))))
                .doesNotThrowAnyException();
    }

    @Test
    void reservedGatewayUpstreamNameIsRejected() {
        assertThatThrownBy(() -> new UpstreamProperties(Map.of("gateway", HTTP)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gateway");
    }

    @Test
    void syncWaitOverSixtySecondsIsRejected() {
        assertThatThrownBy(() -> new ApprovalProperties(
                Duration.ofMinutes(15), Duration.ofSeconds(61), Duration.ofSeconds(30),
                "http://localhost:8080/approvals", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sync-wait");

        assertThatCode(() -> new ApprovalProperties(
                Duration.ofMinutes(15), Duration.ofSeconds(60), Duration.ofSeconds(30),
                "http://localhost:8080/approvals", null, null))
                .doesNotThrowAnyException();
    }

    @Test
    void devLoginWithoutSecretIsRejected() {
        MockEnvironment missingSecret = new MockEnvironment()
                .withProperty("spring.ai.mcp.server.modern.request-state-secret", "x".repeat(32))
                .withProperty("vetogate.security.dev-login", "true");

        assertThatThrownBy(() -> new RequiredSettings(missingSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dev-hmac-secret");

        MockEnvironment blankSecret = new MockEnvironment()
                .withProperty("spring.ai.mcp.server.modern.request-state-secret", "x".repeat(32))
                .withProperty("vetogate.security.dev-login", "true")
                .withProperty("vetogate.security.dev-hmac-secret", "   ");

        assertThatThrownBy(() -> new RequiredSettings(blankSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dev-hmac-secret");

        assertThatThrownBy(() -> new AgentIdentityProperties(
                new AgentIdentityProperties.Claims("sub", "on_behalf_of", "sid"), null, "vetogate", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dev-hmac-secret");

        MockEnvironment valid = new MockEnvironment()
                .withProperty("spring.ai.mcp.server.modern.request-state-secret", "x".repeat(32))
                .withProperty("vetogate.security.dev-login", "true")
                .withProperty("vetogate.security.dev-hmac-secret", "y".repeat(32));

        assertThatCode(() -> new RequiredSettings(valid)).doesNotThrowAnyException();
    }
}
