package dev.vetogate.gateway.pii;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Integration test verifying {@code vetogate.pii.tools} glob scoping: when only {@code payments.*}
 * is configured, {@code db.read_customer} results are returned unmasked and carry no {@code pii_masked}
 * audit detail.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "vetogate.pii.enabled=true",
                "vetogate.pii.tools=payments.*"
        })
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class PiiToolFilterIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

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

    @Test
    void nonMatchingToolIsNotMaskedAndHasNoPiiAuditDetail() throws Exception {
        McpSchema.CallToolResult result = agent("pii-filter-agent").tool("db.read_customer")
                .arguments(Map.of("customerId", "C-1"))
                .call();

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result))
                .contains("one@example.com")
                .contains("+90 532 000 00 01")
                .contains("TR330006100519786457841326");

        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort
                        + "/api/audit/events?type=tool_call.completed&tool=db.read_customer&agent=pii-filter-agent&limit=1"))
                .header("Authorization", "Bearer " + TestTokens.auditor("pii-auditor"))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> auditResponse;
        try (HttpClient http = HttpClient.newHttpClient()) {
            auditResponse = http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        assertThat(auditResponse.statusCode()).isEqualTo(200);

        JsonNode events = JSON.readTree(auditResponse.body()).path("events");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).path("details").has("pii_masked")).isFalse();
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

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
