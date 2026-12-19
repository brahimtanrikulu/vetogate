package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.vetogate.gateway.catalog.GatewayToolRepository;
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

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end integration test running the gateway with {@code vetogate.policy.engine=opa}
 * against a local fake OPA server.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "vetogate.policy.engine=opa",
                "vetogate.policy.location=",
                "vetogate.policy.opa.version-label=itest"
        })
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class OpaPolicyIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    private static HttpServer fakeOpa;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    PolicyDecider policyDecider;

    @Autowired
    ObjectProvider<PolicyEngine> policyEngineProvider;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
        fakeOpa = startFakeOpa();
        registry.add("vetogate.policy.opa.url", () -> "http://127.0.0.1:" + fakeOpa.getAddress().getPort());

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
    static void tearDown() {
        if (payments != null) {
            payments.close();
        }
        if (fakeOpa != null) {
            fakeOpa.stop(0);
        }
    }

    @Test
    void wiresOpaPolicyDeciderWithoutYamlPolicyEngine() {
        assertThat(policyDecider).isInstanceOf(OpaPolicyDecider.class);
        assertThat(policyEngineProvider.getIfAvailable()).isNull();
    }

    @Test
    void toolsListShowsOnlyToolsMarkedVisibleByOpa() {
        List<String> toolNames = agent("opa-list-agent").tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();

        assertThat(toolNames)
                .contains("payments.get_balance", "payments.refund_payment", GatewayToolRepository.CHECK_APPROVAL_TOOL)
                .doesNotContain("db.read_customer", "db.read_ticket", "db.delete_customer");
    }

    @Test
    void allowedCallIsForwardedAndAuditedWithOpaPolicyVersion() throws Exception {
        McpSchema.CallToolResult result = agent("opa-allow-agent").tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result)).contains("ACC-1 balance: 1500.00");

        HttpResponse<String> auditResponse = get(
                "/api/audit/events?type=tool_call.completed&tool=payments.get_balance&agent=opa-allow-agent&limit=1",
                TestTokens.auditor("opa-auditor"));
        assertThat(auditResponse.statusCode()).isEqualTo(200);

        JsonNode events = JSON.readTree(auditResponse.body()).path("events");
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(event.path("decision").asString("")).isEqualTo("ALLOW");
        assertThat(event.path("ruleId").asString("")).isEqualTo("opa-allow-balance");
        assertThat(event.path("policyVersion").asString("")).startsWith("opa:").isEqualTo("opa:2026-12-18.1");
    }

    @Test
    void deniedCallIsRejectedAndAuditedWithOpaPolicyVersion() throws Exception {
        McpSchema.CallToolResult result = agent("opa-deny-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-1", "amount", 50))
                .call();

        assertThat(result.isError()).isTrue();
        assertThat(text(result))
                .contains("Denied by policy")
                .contains("opa-deny-refund")
                .contains("opa:2026-12-18.1");

        HttpResponse<String> auditResponse = get(
                "/api/audit/events?type=tool_call.denied&tool=payments.refund_payment&agent=opa-deny-agent&limit=1",
                TestTokens.auditor("opa-auditor"));
        assertThat(auditResponse.statusCode()).isEqualTo(200);

        JsonNode events = JSON.readTree(auditResponse.body()).path("events");
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(event.path("decision").asString("")).isEqualTo("DENY");
        assertThat(event.path("ruleId").asString("")).isEqualTo("opa-deny-refund");
        assertThat(event.path("policyVersion").asString("")).startsWith("opa:").isEqualTo("opa:2026-12-18.1");
    }

    private static HttpServer startFakeOpa() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/data/vetogate/visible", exchange -> {
            JsonNode req = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String tool = req.path("input").path("tool").asString("");
            boolean visible = "payments.get_balance".equals(tool) || "payments.refund_payment".equals(tool);
            sendJson(exchange, 200, "{\"result\":" + visible + "}");
        });
        server.createContext("/v1/data/vetogate/decision", exchange -> {
            JsonNode req = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String tool = req.path("input").path("tool").asString("");
            if ("payments.get_balance".equals(tool)) {
                sendJson(exchange, 200, """
                        {
                          "result": {
                            "effect": "allow",
                            "risk": "LOW",
                            "rule_id": "opa-allow-balance",
                            "reason": "Allowed by fake OPA",
                            "policy_version": "2026-12-18.1"
                          }
                        }
                        """);
            }
            else if ("payments.refund_payment".equals(tool)) {
                sendJson(exchange, 200, """
                        {
                          "result": {
                            "effect": "deny",
                            "rule_id": "opa-deny-refund",
                            "reason": "Denied by fake OPA",
                            "policy_version": "2026-12-18.1"
                          }
                        }
                        """);
            }
            else {
                sendJson(exchange, 200, "{}");
            }
        });
        server.start();
        return server;
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
        exchange.close();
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

    private HttpResponse<String> get(String path, String bearerToken) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Accept", "application/json")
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
