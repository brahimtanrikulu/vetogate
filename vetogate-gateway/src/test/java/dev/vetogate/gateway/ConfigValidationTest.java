package dev.vetogate.gateway;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.budget.BudgetProperties;
import dev.vetogate.gateway.budget.RedisFailureMode;
import dev.vetogate.gateway.config.RequiredSettings;
import dev.vetogate.gateway.security.AgentIdentityProperties;
import dev.vetogate.gateway.upstream.UpstreamProperties;
import dev.vetogate.gateway.upstream.UpstreamProperties.Upstream;
import org.junit.jupiter.api.Test;

import org.springframework.mock.env.MockEnvironment;

/** Invalid configuration must prevent application startup. */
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

        assertThatThrownBy(() -> new UpstreamProperties(Map.of("x", both))).hasMessageContaining("exactly one");
        assertThatThrownBy(() -> new UpstreamProperties(Map.of("x", neither))).hasMessageContaining("exactly one");
    }

    @Test
    void upstreamNameCannotBreakNamespace() {
        for (String bad : List.of("pay.ments", "Payments", "1db", "", "a".repeat(33))) {
            assertThatThrownBy(() -> new UpstreamProperties(Map.of(bad, HTTP)))
                    .as(bad)
                    .hasMessageContaining("Invalid upstream name");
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

    @Test
    void invalidBudgetSettingsAreRejected() {
        BudgetProperties.Limits validLimits = BudgetProperties.Limits.defaults();
        BudgetProperties.Loop validLoop = BudgetProperties.Loop.defaults();

        assertThatCode(() -> new BudgetProperties(true, RedisFailureMode.DENY, Duration.ofHours(1),
                validLimits, validLoop)).doesNotThrowAnyException();

        assertThatThrownBy(() -> new BudgetProperties(true, RedisFailureMode.DENY, Duration.ZERO,
                validLimits, validLoop))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("window");

        assertThatThrownBy(() -> new BudgetProperties(true, RedisFailureMode.DENY, Duration.ofSeconds(-5),
                validLimits, validLoop))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("window");

        assertThatThrownBy(() -> new BudgetProperties.ScopeLimits(-1, Duration.ZERO, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");

        assertThatThrownBy(() -> new BudgetProperties.ScopeLimits(0, Duration.ofSeconds(-1), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");

        assertThatThrownBy(() -> new BudgetProperties.ScopeLimits(0, Duration.ofNanos(500), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1ms");

        assertThatThrownBy(() -> new BudgetProperties.ScopeLimits(0, Duration.ZERO, -10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");

        assertThatThrownBy(() -> new BudgetProperties.Loop(Duration.ofSeconds(60), 1, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("threshold");

        assertThatThrownBy(() -> new BudgetProperties.Loop(Duration.ofSeconds(60), 0, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("threshold");

        assertThatThrownBy(() -> new BudgetProperties.Loop(Duration.ZERO, 5, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("loop.window");

        assertThatThrownBy(() -> new BudgetProperties.Loop(Duration.ofSeconds(60), 5, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("loop.cooldown");

        assertThatThrownBy(() -> new BudgetProperties.Loop(Duration.ofSeconds(60), 5, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("loop.cooldown");
    }
}
