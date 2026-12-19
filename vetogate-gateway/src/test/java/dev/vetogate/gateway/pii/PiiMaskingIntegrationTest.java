package dev.vetogate.gateway.pii;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.demotools.payments.PaymentTools;
import dev.vetogate.gateway.common.CanonicalHash;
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
 * End-to-end integration tests for PII masking across MCP tool results, audit metadata,
 * approval API views, and raw execution against upstreams.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "vetogate.pii.enabled=true")
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class PiiMaskingIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    JdbcClient jdbc;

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
    void mcpReadCustomerMasksPiiAndRecordsCountsInAudit() throws Exception {
        McpSchema.CallToolResult result = agent("pii-read-agent").tool("db.read_customer")
                .arguments(Map.of("customerId", "C-1"))
                .call();

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        String body = text(result);
        assertThat(body)
                .contains("C-1: Demo Customer One")
                .contains("o***@example.com")
                .contains("+90 *** *** ** 01")
                .contains("TR33****1326")
                .doesNotContain("one@example.com")
                .doesNotContain("+90 532 000 00 01")
                .doesNotContain("TR330006100519786457841326");

        HttpResponse<String> auditResponse = get(
                "/api/audit/events?type=tool_call.completed&tool=db.read_customer&agent=pii-read-agent&limit=1",
                TestTokens.auditor("pii-auditor"));
        assertThat(auditResponse.statusCode()).isEqualTo(200);

        JsonNode events = JSON.readTree(auditResponse.body()).path("events");
        assertThat(events).hasSize(1);
        JsonNode details = events.get(0).path("details");
        JsonNode piiMasked = details.path("pii_masked");
        assertThat(piiMasked.path("email").asInt()).isEqualTo(1);
        assertThat(piiMasked.path("phone").asInt()).isEqualTo(1);
        assertThat(piiMasked.path("iban").asInt()).isEqualTo(1);

        // result_hash keeps hashing the original unmasked upstream result.
        String recordedHash = details.path("result_hash").asString("");
        assertThat(recordedHash).hasSize(64);
        assertThat(recordedHash).isNotEqualTo(CanonicalHash.sha256Json(result));

        HttpResponse<String> verifyResponse = get("/api/audit/verify", TestTokens.auditor("pii-auditor"));
        assertThat(verifyResponse.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(verifyResponse.body()).path("valid").booleanValue()).isTrue();
    }

    @Test
    void approvalViewMasksArgumentsAndResultWhileExecutionUsesRawValue() throws Exception {
        String rawEmail = "refund-raw@example.com";
        String maskedEmail = "r***@example.com";

        McpSchema.CallToolResult pending = agent("test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", rawEmail, "amount", 5000))
                .call();

        assertThat(pending.isError()).isTrue();
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) pending.structuredContent();
        assertThat(structured.get("status")).isEqualTo("PENDING");
        String approvalId = structured.get("approval_id").toString();

        // Human-facing API masks the email in arguments.
        HttpResponse<String> getBefore = get("/api/approvals/" + approvalId, TestTokens.approver("mehmet"));
        assertThat(getBefore.statusCode()).isEqualTo(200);
        assertThat(getBefore.body()).doesNotContain(rawEmail);
        assertThat(JSON.readTree(getBefore.body()).path("arguments").path("accountId").asString(""))
                .isEqualTo(maskedEmail);

        // Database keeps the raw arguments.
        String storedArgs = jdbc.sql("select arguments::text from approvals where id = :id")
                .param("id", UUID.fromString(approvalId))
                .query(String.class)
                .single();
        assertThat(storedArgs).contains(rawEmail);

        // Approve the request; response still masks arguments.
        HttpResponse<String> approveRes = postJson(
                "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"),
                "{\"reason\":\"verified\"}");
        assertThat(approveRes.statusCode()).isEqualTo(200);
        assertThat(approveRes.body()).doesNotContain(rawEmail);
        assertThat(JSON.readTree(approveRes.body()).path("arguments").path("accountId").asString(""))
                .isEqualTo(maskedEmail);

        // Agent executes via gateway.check_approval and receives a masked result.
        McpSchema.CallToolResult executed = agent("test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(executed))
                .contains("Refund processed: " + maskedEmail)
                .doesNotContain(rawEmail);

        // Upstream demo-payments actually received and credited the raw email account.
        PaymentTools paymentTools = payments.getBean(PaymentTools.class);
        assertThat(paymentTools.getBalance(rawEmail)).contains(rawEmail + " balance: 5000.0");
        assertThat(paymentTools.getBalance(maskedEmail)).contains("Account not found");

        // Approval view after execution masks the stored result while DB keeps raw result.
        HttpResponse<String> getAfter = get("/api/approvals/" + approvalId, TestTokens.approver("mehmet"));
        assertThat(getAfter.statusCode()).isEqualTo(200);
        assertThat(getAfter.body()).contains(maskedEmail).doesNotContain(rawEmail);

        String storedResult = jdbc.sql("select result::text from approvals where id = :id")
                .param("id", UUID.fromString(approvalId))
                .query(String.class)
                .single();
        assertThat(storedResult).contains(rawEmail);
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

    private HttpResponse<String> postJson(String path, String bearerToken, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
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
