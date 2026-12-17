package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import dev.vetogate.testupstream.RugServer;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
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
 * Verifies {@code on-redis-failure=deny} (default, fail-closed) and {@code allow} (fail-open)
 * behavior when Redis is unreachable, as well as the 503 response on {@code /api/circuits}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(PostgresTestConfig.class)
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-rug-test.yml",
        "vetogate.budget.on-redis-failure=deny",
        "spring.data.redis.timeout=500ms",
        "spring.data.redis.connect-timeout=500ms"
})
class RedisDownTest {

    private static final int CLOSED_REDIS_PORT = findClosedPort();

    private static ConfigurableApplicationContext rugServer;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void registerUpstreamsAndClosedRedis(DynamicPropertyRegistry registry) {
        if (rugServer == null) {
            rugServer = RugServer.start();
        }
        registry.add("vetogate.upstreams.rug.url", () -> TestUpstreams.url(rugServer));
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", () -> CLOSED_REDIS_PORT);
    }

    @AfterAll
    static void stopUpstream() {
        if (rugServer != null) {
            rugServer.close();
            rugServer = null;
        }
    }

    @Test
    void denyModeRejectsCallWithoutReachingUpstream() {
        RugServer.MutableToolRepository upstream = rugServer.getBean(RugServer.MutableToolRepository.class);
        int before = upstream.callCount();

        McpSchema.CallToolResult result = agent(gatewayPort).tool("rug.transfer")
                .arguments(Map.of("amount", 10))
                .call();

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Budget service unavailable; call rejected for safety");
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
        assertThat(structured.get("vetogate_error")).isEqualTo("budget_unavailable");
        assertThat(upstream.callCount()).isEqualTo(before);
    }

    @Test
    void circuitsApiReturns503ProblemDetailWhenRedisIsDown() throws Exception {
        String adminToken = TestTokens.admin("admin-user");

        HttpResponse<String> list = request(gatewayPort, "GET", "/api/circuits", adminToken);
        assertThat(list.statusCode()).isEqualTo(503);
        assertThat(list.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        HttpResponse<String> reset = request(
                gatewayPort, "DELETE", "/api/circuits/00000000000000000000000000000000", adminToken);
        assertThat(reset.statusCode()).isEqualTo(503);
        assertThat(reset.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));
    }

    @Nested
    @TestPropertySource(properties = "vetogate.budget.on-redis-failure=allow")
    class AllowMode {

        @LocalServerPort
        int allowPort;

        @Test
        void allowModeForwardsCallWhenRedisIsDown() {
            RugServer.MutableToolRepository upstream = rugServer.getBean(RugServer.MutableToolRepository.class);
            int before = upstream.callCount();

            McpSchema.CallToolResult result = agent(allowPort).tool("rug.transfer")
                    .arguments(Map.of("amount", 10))
                    .call();

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(upstream.callCount()).isEqualTo(before + 1);
        }
    }

    private static McpSyncClient agent(int port) {
        String token = TestTokens.agent("redis-down-agent");
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder("redis-down-agent", "0.0.1").build())
                .build();
    }

    private static HttpResponse<String> request(int port, String method, String path, String token)
            throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static int findClosedPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
        catch (IOException e) {
            throw new IllegalStateException("Could not find a free port for test", e);
        }
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
