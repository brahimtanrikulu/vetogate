package dev.vetogate.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Verifies that {@link SecurityConfig} reads the MCP endpoint path from
 * {@code spring.ai.mcp.server.modern.mcp-endpoint} instead of hard-coding {@code /mcp}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = "spring.ai.mcp.server.modern.mcp-endpoint=/agent-mcp")
class CustomMcpEndpointTest {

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
    void customMcpEndpointRejectsUnauthenticatedRequestWith401() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + "/agent-mcp"))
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
    void customMcpEndpointAllowsAuthenticatedAgent() {
        String token = TestTokens.agent("test-agent");
        McpSyncClient client = McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/agent-mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder("test-agent", "0.0.1").build())
                .build();

        List<String> tools = client.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(tools).contains("payments.get_balance", "gateway.check_approval");

        McpSchema.CallToolResult result = client.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void normalizeMcpEndpointHandlesDefaultsAndSlashes() {
        assertThat(SecurityConfig.normalizeMcpEndpoint(null)).isEqualTo("/mcp");
        assertThat(SecurityConfig.normalizeMcpEndpoint("   ")).isEqualTo("/mcp");
        assertThat(SecurityConfig.normalizeMcpEndpoint("/mcp")).isEqualTo("/mcp");
        assertThat(SecurityConfig.normalizeMcpEndpoint("/agent-mcp/")).isEqualTo("/agent-mcp");
        assertThat(SecurityConfig.normalizeMcpEndpoint("agent-mcp")).isEqualTo("/agent-mcp");
        assertThat(SecurityConfig.normalizeMcpEndpoint("/")).isEqualTo("/");
    }
}
