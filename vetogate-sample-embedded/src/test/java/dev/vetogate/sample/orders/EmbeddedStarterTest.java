package dev.vetogate.sample.orders;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import dev.vetogate.sample.orders.support.PostgresTestConfig;
import dev.vetogate.sample.orders.support.RedisTestConfig;
import dev.vetogate.sample.orders.support.TestTokens;
import dev.vetogate.sample.orders.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Verifies that {@link OrderServiceApplication} and the embedded Vetogate starter coexist in one
 * Spring Boot process: host endpoints keep their own security and Flyway migrations while Vetogate
 * auto-configures {@code /mcp}, its own Flyway history table, and the approval screen.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class EmbeddedStarterTest {

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper jsonMapper;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        payments = TestUpstreams.startPayments();
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
    }

    @AfterAll
    static void stopUpstream() {
        if (payments != null) {
            payments.close();
        }
    }

    @Test
    void hostOrderEndpointReturnsSeededOrderWithoutToken() throws Exception {
        HttpResponse<String> response = get("/orders/1");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).contains("application/json"));

        OrderController.Order order = jsonMapper.readValue(response.body(), OrderController.Order.class);
        assertThat(order.id()).isEqualTo(1L);
        assertThat(order.customer()).isEqualTo("Acme Corp");
        assertThat(order.total()).isEqualByComparingTo("250.00");
    }

    @Test
    void hostOrderEndpointReturnsNotFoundWhenAbsent() throws Exception {
        HttpResponse<String> response = get("/orders/999");

        assertThat(response.statusCode()).isEqualTo(404);
    }

    @Test
    void mcpEndpointRejectsUnauthenticatedRequest() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", "server/discover")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{}}"))
                .build();

        HttpResponse<String> response;
        try (HttpClient http = HttpClient.newHttpClient()) {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("Bearer"));
    }

    @Test
    void authenticatedAgentListsAndCallsUpstreamTool() {
        McpSyncClient client = agent("order-agent");

        List<String> tools = client.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(tools).contains("payments.get_balance", "gateway.check_approval");

        McpSchema.CallToolResult result = client.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result)).contains("ACC-1 balance: 1500.00");
    }

    @Test
    void hostAndVetogateMigrationsKeepSeparateHistoriesAndTables() {
        long hostMigrations = jdbc.sql("select count(*) from flyway_schema_history")
                .query(Long.class)
                .single();
        long vetogateMigrations = jdbc.sql("select count(*) from vetogate_schema_history")
                .query(Long.class)
                .single();

        assertThat(hostMigrations).isGreaterThan(0);
        assertThat(vetogateMigrations).isGreaterThan(0);

        List<String> tables = jdbc.sql("""
                select table_name
                  from information_schema.tables
                 where table_schema = current_schema()
                """)
                .query(String.class)
                .list();
        assertThat(tables).contains("orders", "approvals", "audit_events");
    }

    @Test
    void approvalScreenIsServedFromStarter() throws Exception {
        HttpResponse<String> response = get("/approvals/");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).contains("text/html"));
        assertThat(response.body()).containsIgnoringCase("<html");
    }

    private McpSyncClient agent(String agentId) {
        String token = TestTokens.agent(agentId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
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
