package dev.vetogate.gateway.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.sun.net.httpserver.HttpServer;
import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalStatus;
import dev.vetogate.gateway.approval.ExecutionState;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Unit tests for {@link SlackProperties}, {@link SlackApprovalNotifier}, and {@link SlackClient}. */
class SlackComponentsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void disabledPropertiesAllowUnsetCredentials() {
        SlackProperties properties = new SlackProperties(
                false, null, null, null, null, null, false, null);

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.apiBaseUrl()).isEqualTo(SlackProperties.DEFAULT_API_BASE_URL);
        assertThat(properties.maxClockSkew()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.approvers()).isEmpty();
    }

    @Test
    void enabledPropertiesValidateRequiredFieldsAndRedactSecretsInToString() {
        assertThatThrownBy(() -> new SlackProperties(
                true, " ", "secret", "C1", "https://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bot-token");

        assertThatThrownBy(() -> new SlackProperties(
                true, "xoxb-1", "", "C1", "https://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("signing-secret");

        assertThatThrownBy(() -> new SlackProperties(
                true, "xoxb-1", "secret", "", "https://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("channel");

        assertThatThrownBy(() -> new SlackProperties(
                true, "xoxb-1", "secret", "C1", "https://slack.com/api", Duration.ofMinutes(5), false, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("approvers");

        assertThatThrownBy(() -> new SlackProperties(
                true, "xoxb-1", "secret", "C1", "ftp://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("api-base-url");

        SlackProperties valid = new SlackProperties(
                true, "xoxb-super-secret", "signing-super-secret", "C1",
                "https://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet"));
        assertThat(valid.toString())
                .doesNotContain("xoxb-super-secret")
                .doesNotContain("signing-super-secret");
    }

    @Test
    void notifierEscapesMrkdwnAndIncludesTruncatedArgumentsOnlyWhenConfigured() {
        ApprovalProperties approvalProperties = new ApprovalProperties(
                Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofSeconds(30),
                "https://vetogate.local/approvals", null, null);
        SlackProperties withoutArgsProps = new SlackProperties(
                true, "xoxb-token", "secret", "C1",
                "https://slack.com/api", Duration.ofMinutes(5), false, Map.of("U1", "mehmet"));
        SlackProperties withArgsProps = new SlackProperties(
                true, "xoxb-token", "secret", "C1",
                "https://slack.com/api", Duration.ofMinutes(5), true, Map.of("U1", "mehmet"));

        Approval approval = new Approval(
                UUID.randomUUID(),
                "payments.refund_payment",
                "payments",
                "refund_payment",
                Map.of("note", "A & <B> > C " + "x".repeat(3000)),
                "agent<1>&co",
                "alice<admin>",
                "sess-1",
                "corr-1",
                "2026-12-18.1",
                "rule<1>&high",
                ApprovalStatus.PENDING,
                Instant.parse("2026-12-18T00:00:00Z"),
                Instant.parse("2026-12-18T00:15:00Z"),
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);

        SlackApprovalNotifier notifierWithoutArgs = new SlackApprovalNotifier(
                withoutArgsProps, approvalProperties, new SlackClient(withoutArgsProps, JSON), JSON);
        String jsonWithoutArgs = JSON.writeValueAsString(notifierWithoutArgs.buildPendingMessage(approval));
        assertThat(jsonWithoutArgs)
                .contains("agent&lt;1&gt;&amp;co")
                .contains("alice&lt;admin&gt;")
                .contains("rule&lt;1&gt;&amp;high")
                .doesNotContain("A &amp; &lt;B&gt;")
                .doesNotContain("xxxx");

        SlackApprovalNotifier notifierWithArgs = new SlackApprovalNotifier(
                withArgsProps, approvalProperties, new SlackClient(withArgsProps, JSON), JSON);
        JsonNode withArgsNode = JSON.readTree(JSON.writeValueAsString(notifierWithArgs.buildPendingMessage(approval)));
        JsonNode argsBlock = withArgsNode.get("blocks").get(2);
        String argsText = argsBlock.get("text").get("text").asString();
        assertThat(argsText)
                .startsWith("*Arguments:*\n```")
                .endsWith("```")
                .contains("A &amp; &lt;B&gt; &gt; C");
        String innerCode = argsText.substring("*Arguments:*\n```".length(), argsText.length() - 3);
        assertThat(innerCode.length()).isLessThanOrEqualTo(SlackApprovalNotifier.MAX_ARGUMENTS_CHARS);
        assertThat(innerCode).endsWith("...");
    }

    @Test
    void slackClientEnforcesResponseUrlAllowlistAndHandlesOkFalse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat.postMessage", exchange -> {
            byte[] body = "{\"ok\":false,\"error\":\"channel_not_found\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            SlackProperties properties = new SlackProperties(
                    true, "xoxb-token", "secret", "C1",
                    baseUrl, Duration.ofMinutes(5), false, Map.of("U1", "mehmet"));
            SlackClient client = new SlackClient(properties, JSON);

            assertThat(client.isAllowedResponseUrl("https://hooks.slack.com/actions/T1/2/3")).isTrue();
            assertThat(client.isAllowedResponseUrl(baseUrl + "/response/123")).isTrue();
            assertThat(client.isAllowedResponseUrl("http://hooks.slack.com/actions/T1/2/3")).isFalse();
            assertThat(client.isAllowedResponseUrl("https://evil.example/hook")).isFalse();
            assertThat(client.isAllowedResponseUrl("https://hooks.slack.com.evil.example/hook")).isFalse();
            assertThat(client.isAllowedResponseUrl("https://hooks.slack.com@evil.example/hook")).isFalse();
            assertThat(client.isAllowedResponseUrl("http://127.0.0.1:1/response/123")).isFalse();
            assertThat(client.isAllowedResponseUrl(null)).isFalse();
            assertThat(client.isAllowedResponseUrl("   ")).isFalse();

            assertThatCode(() -> client.postMessage(Map.of("channel", "C1", "text", "hi")))
                    .doesNotThrowAnyException();
        }
        finally {
            server.stop(0);
        }
    }
}
