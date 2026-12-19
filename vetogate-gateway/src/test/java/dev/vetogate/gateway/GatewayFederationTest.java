package dev.vetogate.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Phase 1: end-to-end agent → gateway → two upstreams over MCP 2026-07-28.
 * <ul>
 * <li>{@code payments}: HTTP upstream (demo payments server in the same JVM).</li>
 * <li>{@code db}: stdio upstream (demo customer database in a separate JVM spawned by the gateway).</li>
 * </ul>
 * The agent uses a real modern MCP client authenticating to the gateway with a JWT.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class GatewayFederationTest {

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        payments = TestUpstreams.startPayments();
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
        registry.add("vetogate.upstreams.db.command", TestUpstreams::javaCommand);
        List<String> args = TestUpstreams.customersStdioArgs();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            registry.add("vetogate.upstreams.db.args[" + i + "]", () -> arg);
        }
    }

    @AfterAll
    static void stopUpstream() {
        if (payments != null) {
            payments.close();
        }
    }

    @Nested
    class Catalog {

        @Test
        void agentSeesAllowedToolsFromBothUpstreams() {
            List<String> names = agent().tools().list().tools().stream().map(McpSchema.Tool::name).toList();

            assertThat(names).containsExactlyInAnyOrder(
                    "payments.get_balance", "payments.refund_payment",
                    "db.read_customer", "db.read_ticket", "gateway.check_approval");
        }

        @Test
        void otherAgentDoesNotSeeRefundTool() {
            List<String> names = agent("other-agent").tools().list().tools().stream()
                    .map(McpSchema.Tool::name)
                    .toList();

            assertThat(names).containsExactlyInAnyOrder(
                    "payments.get_balance", "db.read_customer", "db.read_ticket", "gateway.check_approval");
        }

        @Test
        void discoverAdvertisesTools() {
            McpSchema.DiscoverResult discover = agent().discover();

            assertThat(discover.supportedVersions()).contains("2026-07-28");
            assertThat(discover.capabilities().tools()).isNotNull();
        }
    }

    @Nested
    class Calls {

        @Test
        void httpUpstreamCallIsForwarded() {
            McpSchema.CallToolResult result = agent().tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .call();

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(result)).contains("ACC-1 balance: 1500.00");
        }

        @Test
        void stdioUpstreamCallIsForwarded() {
            McpSchema.CallToolResult result = agent().tool("db.read_customer")
                    .arguments(Map.of("customerId", "C-1"))
                    .call();

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(result)).contains("C-1: Demo Customer One");
        }

        @Test
        void correlationIdReachesHttpUpstream() {
            var seen = payments.getBean(TestUpstreams.SeenCorrelationIds.class);
            int before = seen.values().size();

            agent().tool("payments.get_balance").arguments(Map.of("accountId", "ACC-2")).call();

            List<String> after = seen.values();
            assertThat(after).hasSizeGreaterThan(before);
            assertThat(after.getLast()).matches("[0-9a-f-]{36}");
        }

        @Test
        void deniedDeleteToolIsNotForwardedAndCustomerRemains() {
            Throwable error = catchThrowable(() -> {
                McpSchema.CallToolResult result = agent().tool("db.delete_customer")
                        .arguments(Map.of("customerId", "C-2"))
                        .call();
                assertThat(result.isError()).isTrue();
            });
            if (error instanceof AssertionError assertion) {
                throw assertion;
            }

            McpSchema.CallToolResult read = agent().tool("db.read_customer")
                    .arguments(Map.of("customerId", "C-2"))
                    .call();
            assertThat(read.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(read)).contains("C-2: Demo Customer Two");
        }

        @Test
        void highRiskRefundIsBlockedUntilApprovalEnabled() {
            McpSchema.CallToolResult result = agent().tool("payments.refund_payment")
                    .arguments(Map.of("accountId", "ACC-1", "amount", 5000))
                    .call();

            assertThat(result.isError()).isTrue();
            assertThat(text(result)).contains("PENDING").contains("approval_id").contains("gateway.check_approval");
            assertThat(result.structuredContent()).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
            assertThat(structured.get("status")).isEqualTo("PENDING");
            assertThat(structured.get("approval_id")).asString().matches("[0-9a-f-]{36}");

            McpSchema.CallToolResult balance = agent().tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .call();
            assertThat(balance.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(balance)).contains("ACC-1 balance: 1500.00");
        }

        @Test
        void mediumRiskRefundSucceedsForAllowedAgent() {
            McpSchema.CallToolResult result = agent().tool("payments.refund_payment")
                    .arguments(Map.of("accountId", "ACC-2", "amount", 10))
                    .call();

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(result)).contains("Refund processed: ACC-2");
        }

        @ParameterizedTest
        @ValueSource(strings = { "payments.delete_everything", "nope.get_balance", "get_balance", ".get_balance" })
        void toolsOutsideTheCatalogAreNotForwarded(String name) {
            Throwable error = catchThrowable(() -> {
                McpSchema.CallToolResult result = agent().tool(name).arguments(Map.of()).call();
                assertThat(result.isError()).isTrue();
            });
            // Protocol errors are also acceptable: what matters is that the call never reaches an upstream.
            if (error instanceof AssertionError assertion) {
                throw assertion;
            }
        }
    }

    @Nested
    class Identity {

        @Test
        void requestWithoutTokenIsRejected() throws Exception {
            HttpResponse<String> response = post(null, Map.of());

            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(
                    value -> assertThat(value).startsWith("Bearer"));
            assertThat(response.headers().firstValue("X-Correlation-Id")).isPresent();
        }

        @Test
        void tokenSignedWithAnotherKeyIsRejected() throws Exception {
            String forged = TestTokens.token("another-secret-another-secret-0123456789",
                    claims -> claims.subject("evil-agent"));

            assertThat(post(forged, Map.of()).statusCode()).isEqualTo(401);
        }

        @Test
        void tokenWithoutAgentIsRejected() throws Exception {
            String noAgent = TestTokens.token(TestTokens.SECRET, claims -> claims.claim("on_behalf_of", "ayse"));

            assertThat(post(noAgent, Map.of()).statusCode()).isEqualTo(401);
        }

        @Test
        void tokenForAnotherAudienceIsRejected() throws Exception {
            String otherAudience = TestTokens.token(TestTokens.SECRET,
                    claims -> claims.subject("agent-1").audience(List.of("some-other-api")));

            assertThat(post(otherAudience, Map.of()).statusCode()).isEqualTo(401);
        }

        @Test
        void expiredTokenIsRejected() throws Exception {
            Instant past = Instant.now().minusSeconds(3600);
            String expired = TestTokens.token(TestTokens.SECRET,
                    claims -> claims.subject("agent-1").issuedAt(past).expiresAt(past.plusSeconds(60)));

            assertThat(post(expired, Map.of()).statusCode()).isEqualTo(401);
        }

        @Test
        void gatewayOpensSessionWhenAgentSendsNone() throws Exception {
            HttpResponse<String> response = post(TestTokens.agent("agent-1"), Map.of());

            assertThat(response.statusCode()).isNotIn(401, 403);
            assertThat(response.headers().firstValue("X-Gateway-Session")).isPresent();
        }

        @Test
        void sessionHeaderIsKept() throws Exception {
            HttpResponse<String> response = post(TestTokens.agent("agent-1"),
                    Map.of("X-Gateway-Session", "my-session-0001"));

            assertThat(response.headers().firstValue("X-Gateway-Session")).hasValue("my-session-0001");
        }

        @Test
        void sessionClaimWinsOverHeader() throws Exception {
            String token = TestTokens.token(TestTokens.SECRET,
                    claims -> claims.subject("agent-1").claim("sid", "jwt-session-0001"));

            HttpResponse<String> response = post(token, Map.of("X-Gateway-Session", "header-session-01"));

            assertThat(response.headers().firstValue("X-Gateway-Session")).hasValue("jwt-session-0001");
        }

        @Test
        void malformedSessionIsRejected() throws Exception {
            HttpResponse<String> response = post(TestTokens.agent("agent-1"),
                    Map.of("X-Gateway-Session", "x\"; DROP"));

            assertThat(response.statusCode()).isEqualTo(400);
        }
    }

    private McpSyncClient agent() {
        return agent("test-agent");
    }

    private McpSyncClient agent(String agentId) {
        String token = TestTokens.agent(agentId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    /** Raw {@code server/discover} request for inspecting headers and status codes. */
    private HttpResponse<String> post(String token, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", "server/discover")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{}}"));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        extraHeaders.forEach(request::header);
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
