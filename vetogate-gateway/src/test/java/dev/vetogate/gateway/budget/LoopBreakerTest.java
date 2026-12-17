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
 * Faz 4 döngü kesici ve {@code /api/circuits} yönetim API'si uçtan uca testleri.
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

        // İlk 4 aynı çağrı geçer.
        for (int i = 1; i <= 4; i++) {
            McpSchema.CallToolResult result = agent.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .call();
            assertThat(result.isError()).as("Çağrı #%d geçmeli", i).isNotEqualTo(Boolean.TRUE);
        }

        // 5'inci çağrıda devre açılır ve reddedilir.
        McpSchema.CallToolResult fifth = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(fifth.isError()).isTrue();
        Map<String, Object> fifthStructured = structured(fifth);
        assertThat(fifthStructured.get("vetogate_error")).isEqualTo("loop_detected");
        assertThat(fifthStructured.get("tool")).isEqualTo("payments.get_balance");
        assertThat(((Number) fifthStructured.get("retry_after_seconds")).longValue()).isGreaterThan(0L);

        // 6'ncı çağrı farklı argümanla bile devre açık olduğu için reddedilir.
        McpSchema.CallToolResult sixthDifferentArgs = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-2"))
                .call();
        assertThat(sixthDifferentArgs.isError()).isTrue();
        assertThat(structured(sixthDifferentArgs).get("vetogate_error")).isEqualTo("loop_detected");

        // Farklı bir araç etkilenmez ve geçer.
        McpSchema.CallToolResult otherTool = agent.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-2", "amount", 10))
                .call();
        assertThat(otherTool.isError()).isNotEqualTo(Boolean.TRUE);

        // Yalnız approve yetkisi olan token /api/circuits için 403 alır.
        HttpResponse<String> approveOnlyList = get("/api/circuits", TestTokens.approver("mehmet"));
        assertThat(approveOnlyList.statusCode()).isEqualTo(403);

        // Admin token açık devreyi listeler.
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

        // Geçersiz devre kimliği 400, olmayan kimlik 404 döner.
        HttpResponse<String> badId = delete("/api/circuits/not-valid-hex", adminToken);
        assertThat(badId.statusCode()).isEqualTo(400);
        assertThat(badId.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        HttpResponse<String> missingId = delete("/api/circuits/00000000000000000000000000000000", adminToken);
        assertThat(missingId.statusCode()).isEqualTo(404);
        assertThat(missingId.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        // Approve-only token ile sıfırlama 403.
        assertThat(delete("/api/circuits/" + circuitId, TestTokens.approver("mehmet")).statusCode()).isEqualTo(403);

        // Admin token ile sıfırlama 204.
        HttpResponse<String> reset = delete("/api/circuits/" + circuitId, adminToken);
        assertThat(reset.statusCode()).isEqualTo(204);

        // Aynı id tekrar silinmek istenirse 404.
        assertThat(delete("/api/circuits/" + circuitId, adminToken).statusCode()).isEqualTo(404);

        // Sıfırlama sonrası aynı çağrı yeniden geçer.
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
