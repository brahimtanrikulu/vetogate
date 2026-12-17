package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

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
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Phase 4 end-to-end tests for the loop breaker and {@code /api/circuits} management API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.budget.loop.threshold=5",
        "vetogate.budget.loop.window=60s",
        "vetogate.budget.loop.cooldown=5m"
})
class LoopBreakerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void registerUpstreams(DynamicPropertyRegistry registry) {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
    }

    @AfterAll
    static void stopUpstreams() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
    }

    @Test
    void opensCircuitAtThresholdBlocksSameToolAllowsOtherToolAndResetsViaAdminApi() throws Exception {
        String userId = "loop-user-" + UUID.randomUUID();
        McpSyncClient agent = agent("test-agent", userId);

        // First 4 identical calls pass.
        for (int i = 1; i <= 4; i++) {
            McpSchema.CallToolResult result = agent.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .call();
            assertThat(result.isError()).as("Call #%d should pass", i).isNotEqualTo(Boolean.TRUE);
        }

        // The 5th call opens the circuit and is rejected.
        McpSchema.CallToolResult fifth = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(fifth.isError()).isTrue();
        Map<String, Object> fifthStructured = structured(fifth);
        assertThat(fifthStructured.get("vetogate_error")).isEqualTo("loop_detected");
        assertThat(fifthStructured.get("tool")).isEqualTo("payments.get_balance");
        assertThat(((Number) fifthStructured.get("retry_after_seconds")).longValue()).isGreaterThan(0L);

        // The 6th call is rejected even with different arguments because the circuit is open.
        McpSchema.CallToolResult sixthDifferentArgs = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-2"))
                .call();
        assertThat(sixthDifferentArgs.isError()).isTrue();
        assertThat(structured(sixthDifferentArgs).get("vetogate_error")).isEqualTo("loop_detected");

        // A different tool is unaffected and succeeds.
        McpSchema.CallToolResult otherTool = agent.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-2", "amount", 10))
                .call();
        assertThat(otherTool.isError()).isNotEqualTo(Boolean.TRUE);

        // An approve-only token receives 403 on /api/circuits.
        HttpResponse<String> approveOnlyList = get("/api/circuits", TestTokens.approver("mehmet"));
        assertThat(approveOnlyList.statusCode()).isEqualTo(403);

        // An admin token lists the open circuit.
        String adminToken = TestTokens.admin("admin-user");
        HttpResponse<String> adminList = get("/api/circuits", adminToken);
        assertThat(adminList.statusCode()).isEqualTo(200);

        JsonNode listJson = JSON.readTree(adminList.body());
        JsonNode found = null;
        for (JsonNode item : listJson) {
            if ("test-agent".equals(item.path("agentId").asString(""))
                    && userId.equals(item.path("onBehalfOf").asString(""))
                    && "payments.get_balance".equals(item.path("tool").asString(""))) {
                found = item;
                break;
            }
        }
        assertThat(found).isNotNull();
        String circuitId = found.get("id").asString();
        assertThat(circuitId).matches("[0-9a-f]{32}");
        assertThat(found.hasNonNull("openedAt")).isTrue();
        assertThat(found.get("retryAfterSeconds").asLong()).isGreaterThan(0L);

        // Invalid circuit ID returns 400; missing ID returns 404.
        HttpResponse<String> badId = delete("/api/circuits/not-valid-hex", adminToken);
        assertThat(badId.statusCode()).isEqualTo(400);
        assertThat(badId.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        HttpResponse<String> missingId = delete("/api/circuits/00000000000000000000000000000000", adminToken);
        assertThat(missingId.statusCode()).isEqualTo(404);
        assertThat(missingId.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        // Reset with approve-only token returns 403.
        assertThat(delete("/api/circuits/" + circuitId, TestTokens.approver("mehmet")).statusCode()).isEqualTo(403);

        // Reset with admin token returns 204.
        HttpResponse<String> reset = delete("/api/circuits/" + circuitId, adminToken);
        assertThat(reset.statusCode()).isEqualTo(204);

        // Deleting the same ID again returns 404.
        assertThat(delete("/api/circuits/" + circuitId, adminToken).statusCode()).isEqualTo(404);

        // After reset, the same call succeeds again.
        McpSchema.CallToolResult afterReset = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(afterReset.isError()).isNotEqualTo(Boolean.TRUE);
    }

    private McpSyncClient agent(String agentId, String onBehalfOf) {
        String token = TestTokens.agent(agentId, onBehalfOf);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> delete(String path, String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .DELETE()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(McpSchema.CallToolResult result) {
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        return (Map<String, Object>) result.structuredContent();
    }
}
