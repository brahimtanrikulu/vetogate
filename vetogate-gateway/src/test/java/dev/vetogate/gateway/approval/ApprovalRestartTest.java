package dev.vetogate.gateway.approval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import dev.vetogate.gateway.GatewayApplication;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Restart durability test: a {@code PENDING} approval created in context A is approved and
 * executed exactly once in context B after the gateway restarts.
 */
class ApprovalRestartTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void pendingApprovalSurvivesGatewayRestartAndExecutesOnce() throws Exception {
        ConfigurableApplicationContext payments = TestUpstreams.startPayments();
        ConfigurableApplicationContext contextA = null;
        ConfigurableApplicationContext contextB = null;
        try {
            String paymentsUrl = TestUpstreams.url(payments);

            // Context A: create PENDING approval and shut down the context.
            contextA = startGateway(paymentsUrl);
            int portA = portOf(contextA);

            McpSchema.CallToolResult pending = agent(portA, "test-agent").tool("payments.refund_payment")
                    .arguments(Map.of("accountId", "ACC-RESTART", "amount", 7500))
                    .call();
            assertThat(pending.isError()).isTrue();
            @SuppressWarnings("unchecked")
            Map<String, Object> structured = (Map<String, Object>) pending.structuredContent();
            assertThat(structured).isNotNull();
            assertThat(structured.get("status")).isEqualTo("PENDING");
            String approvalId = structured.get("approval_id").toString();

            contextA.close();
            contextA = null;

            // Context B: connect to the same Postgres, approve via REST, and execute via check_approval.
            contextB = startGateway(paymentsUrl);
            int portB = portOf(contextB);

            HttpResponse<String> approveResponse = postApprove(portB, approvalId, TestTokens.approver("mehmet"));
            assertThat(approveResponse.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(approveResponse.body()).get("status").asString()).isEqualTo("APPROVED");

            McpSchema.CallToolResult executed = agent(portB, "test-agent").tool("gateway.check_approval")
                    .arguments(Map.of("approval_id", approvalId))
                    .call();
            assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);
            String firstResultText = text(executed);
            assertThat(firstResultText).contains("Refund processed: ACC-RESTART 7500.0");

            // Second check_approval call returns the same stored result; balance does not increase again.
            McpSchema.CallToolResult repeated = agent(portB, "test-agent").tool("gateway.check_approval")
                    .arguments(Map.of("approval_id", approvalId))
                    .call();
            assertThat(repeated.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(repeated)).isEqualTo(firstResultText);

            McpSchema.CallToolResult balance = agent(portB, "test-agent").tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-RESTART"))
                    .call();
            assertThat(balance.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(balance)).contains("ACC-RESTART balance: 7500.0");
        }
        finally {
            if (contextA != null) {
                contextA.close();
            }
            if (contextB != null) {
                contextB.close();
            }
            payments.close();
        }
    }

    private static ConfigurableApplicationContext startGateway(String paymentsUrl) {
        PostgreSQLContainer postgres = PostgresTestConfig.container();
        return new SpringApplicationBuilder(GatewayApplication.class)
                .profiles("test")
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.data.redis.host=" + RedisTestConfig.host(),
                        "--spring.data.redis.port=" + RedisTestConfig.port(),
                        "--vetogate.upstreams.payments.url=" + paymentsUrl,
                        "--vetogate.approval.sync-wait=200ms");
    }

    private static int portOf(ConfigurableApplicationContext context) {
        return Integer.parseInt(context.getEnvironment().getProperty("local.server.port"));
    }

    private static McpSyncClient agent(int port, String agentId) {
        String token = TestTokens.agent(agentId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private static HttpResponse<String> postApprove(int port, String approvalId, String token)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/approvals/" + approvalId + "/approve"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"Approved after restart\"}"))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
