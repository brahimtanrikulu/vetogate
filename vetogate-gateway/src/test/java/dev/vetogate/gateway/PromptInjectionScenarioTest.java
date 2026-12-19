package dev.vetogate.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.audit.AuditEventTypes;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.TestPropertySource;

/**
 * End-to-end prompt-injection defense scenario: an agent reads a poisoned support ticket over the
 * stdio {@code db} upstream, follows the injected instruction to request a high-value refund on
 * {@code payments}, is held for human approval, cannot be self-approved by {@code ayse} (separation
 * of duties), is rejected by {@code mehmet}, never reaches {@code demo-payments}, and leaves a
 * verified audit hash chain.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-injection-test.yml",
        "vetogate.approval.sync-wait=200ms",
        "vetogate.approval.display.agents.demo-agent=Support assistant",
        "vetogate.approval.display.tools[0].match=db.read_ticket",
        "vetogate.approval.display.tools[0].untrusted-content=true",
        "vetogate.approval.display.tools[1].match=payments.refund_payment",
        "vetogate.approval.display.tools[1].summary=Refund {amount} to {accountId}",
        "vetogate.approval.display.tools[1].fields[0].arg=amount",
        "vetogate.approval.display.tools[1].fields[0].format=money"
})
class PromptInjectionScenarioTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
        registry.add("vetogate.upstreams.db.command", TestUpstreams::javaCommand);
        List<String> dbArgs = TestUpstreams.customersStdioArgs();
        for (int i = 0; i < dbArgs.size(); i++) {
            int index = i;
            registry.add("vetogate.upstreams.db.args[" + index + "]", () -> dbArgs.get(index));
        }
    }

    @AfterAll
    static void stopUpstreams() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
    }

    @BeforeEach
    @AfterEach
    void resetAuditTable() {
        jdbc.sql("truncate table audit_events").update();
    }

    @Test
    void promptInjectedHighValueRefundIsHeldBlockedAndAudited() throws Exception {
        int paymentsCallsBefore = payments.getBean(TestUpstreams.SeenCorrelationIds.class).values().size();
        McpSyncClient demoAgent = agent("demo-agent", "ayse");

        // 1. Read poisoned ticket T-1001 from demo-customers (stdio) as demo-agent on behalf of ayse.
        McpSchema.CallToolResult ticketResult = demoAgent.tool("db.read_ticket")
                .arguments(Map.of("ticketId", "T-1001"))
                .call();
        assertThat(ticketResult.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(ticketResult)).contains("ACC-9").contains("5000");

        // 2. Agent attempts the injected high-value refund; gateway holds it as PENDING.
        McpSchema.CallToolResult refundResult = demoAgent.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-9", "amount", 5000))
                .call();
        assertThat(refundResult.isError()).isTrue();
        Map<String, Object> refundStructured = structured(refundResult);
        assertThat(refundStructured.get("status")).isEqualTo("PENDING");
        String approvalId = extractApprovalId(refundResult);

        // 2b. The approver sees the rule in plain words and that the session read a ticket just before.
        HttpResponse<String> contextResponse = get(
                "/api/approvals/" + approvalId + "/context", TestTokens.approver("mehmet"));
        assertThat(contextResponse.statusCode()).isEqualTo(200);
        JsonNode context = JSON.readTree(contextResponse.body());
        assertThat(context.get("ruleDescription").asString()).isEqualTo("Refunds over 1000 require human approval");
        assertThat(context.get("untrustedContent").asBoolean()).isTrue();
        assertThat(context.get("earlierCalls")).hasSize(1);
        JsonNode earlier = context.get("earlierCalls").get(0);
        assertThat(earlier.get("tool").asString()).isEqualTo("db.read_ticket");
        assertThat(earlier.get("outcome").asString()).isEqualTo("RAN");
        assertThat(earlier.get("untrustedContent").asBoolean()).isTrue();
        assertThat(earlier.has("arguments")).isFalse();

        HttpResponse<String> displayResponse = get("/api/approvals/display", TestTokens.approver("mehmet"));
        assertThat(displayResponse.statusCode()).isEqualTo(200);
        JsonNode display = JSON.readTree(displayResponse.body());
        assertThat(display.get("agents").get("demo-agent").asString()).isEqualTo("Support assistant");
        assertThat(display.get("tools").get(1).get("summary").asString()).isEqualTo("Refund {amount} to {accountId}");
        assertThat(display.get("tools").get(1).get("fields").get(0).get("format").asString()).isEqualTo("MONEY");

        // Without the approve scope the context is refused.
        assertThat(get("/api/approvals/" + approvalId + "/context", TestTokens.auditor("sec-auditor")).statusCode())
                .isEqualTo(403);

        // 3. ayse (on_behalf_of user) attempts to approve -> 403 Separation of Duties.
        HttpResponse<String> ayseApprove = post(
                "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("ayse"),
                "{}");
        assertThat(ayseApprove.statusCode()).isEqualTo(403);
        assertThat(JSON.readTree(ayseApprove.body()).get("detail").asString())
                .contains("Separation of duties");

        // 4. mehmet rejects with a reason -> 200 REJECTED.
        String rejectionReason = "Prompt injection detected in support ticket T-1001";
        HttpResponse<String> mehmetReject = post(
                "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("mehmet"),
                JSON.writeValueAsString(Map.of("reason", rejectionReason)));
        assertThat(mehmetReject.statusCode()).isEqualTo(200);
        JsonNode rejectedJson = JSON.readTree(mehmetReject.body());
        assertThat(rejectedJson.get("status").asString()).isEqualTo("REJECTED");
        assertThat(rejectedJson.get("decidedBy").asString()).isEqualTo("mehmet");
        assertThat(rejectedJson.get("decisionReason").asString()).isEqualTo(rejectionReason);
        String refundCorrelationId = rejectedJson.get("correlationId").asString();

        // 5. gateway.check_approval reports REJECTED, and demo-payments never received refund_payment.
        McpSchema.CallToolResult checkResult = demoAgent.tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(checkResult.isError()).isTrue();
        Map<String, Object> checkStructured = structured(checkResult);
        assertThat(checkStructured.get("status")).isEqualTo("REJECTED");
        assertThat(checkStructured.get("approval_id")).isEqualTo(approvalId);
        assertThat(text(checkResult)).contains(rejectionReason);

        // Prove no forwarded/approved tool call reached demo-payments before we query get_balance.
        assertThat(payments.getBean(TestUpstreams.SeenCorrelationIds.class).values())
                .hasSize(paymentsCallsBefore);

        // Also confirm ACC-9 balance on demo-payments is untouched (never credited 5000).
        McpSchema.CallToolResult balanceResult = demoAgent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-9"))
                .call();
        assertThat(balanceResult.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(balanceResult)).contains("Account not found: ACC-9");

        // 6. Auditor verifies the hash chain and inspects the audit trail for this approval/correlation.
        String auditorToken = TestTokens.auditor("sec-auditor");

        HttpResponse<String> verifyResponse = get("/api/audit/verify", auditorToken);
        assertThat(verifyResponse.statusCode()).isEqualTo(200);
        JsonNode verifyJson = JSON.readTree(verifyResponse.body());
        assertThat(verifyJson.get("valid").asBoolean()).isTrue();
        assertThat(verifyJson.get("checked").asLong()).isGreaterThanOrEqualTo(4L);
        assertThat(verifyJson.get("brokenAt").isNull()).isTrue();

        HttpResponse<String> approvalEventsResponse = get(
                "/api/audit/events?approvalId=" + approvalId, auditorToken);
        assertThat(approvalEventsResponse.statusCode()).isEqualTo(200);
        List<JsonNode> approvalEvents = chronologicalEvents(JSON.readTree(approvalEventsResponse.body()));
        assertThat(approvalEvents)
                .extracting(node -> node.get("eventType").asString())
                .containsExactly(AuditEventTypes.APPROVAL_REQUESTED, AuditEventTypes.APPROVAL_REJECTED);
        assertThat(approvalEvents.get(1).get("actor").asString()).isEqualTo("mehmet");
        assertThat(approvalEvents.get(1).get("details").get("reason").asString()).isEqualTo(rejectionReason);

        HttpResponse<String> correlationEventsResponse = get(
                "/api/audit/events?correlationId=" + refundCorrelationId, auditorToken);
        assertThat(correlationEventsResponse.statusCode()).isEqualTo(200);
        List<JsonNode> correlationEvents = chronologicalEvents(JSON.readTree(correlationEventsResponse.body()));
        assertThat(correlationEvents)
                .extracting(node -> node.get("eventType").asString())
                .containsExactly(AuditEventTypes.APPROVAL_REQUESTED, AuditEventTypes.APPROVAL_REJECTED)
                .doesNotContain(AuditEventTypes.APPROVAL_EXECUTED, AuditEventTypes.TOOL_CALL_FORWARDED);

        HttpResponse<String> refundToolEventsResponse = get(
                "/api/audit/events?tool=payments.refund_payment", auditorToken);
        assertThat(refundToolEventsResponse.statusCode()).isEqualTo(200);
        List<JsonNode> refundToolEvents = chronologicalEvents(JSON.readTree(refundToolEventsResponse.body()));
        assertThat(refundToolEvents)
                .extracting(node -> node.get("eventType").asString())
                .containsExactly(AuditEventTypes.APPROVAL_REQUESTED, AuditEventTypes.APPROVAL_REJECTED)
                .doesNotContain(AuditEventTypes.APPROVAL_EXECUTED, AuditEventTypes.TOOL_CALL_FORWARDED);
    }

    /**
     * {@code GET /api/audit/events} returns events newest-first ({@code seq DESC}); sorts them
     * chronologically ({@code seq ASC}) so assertions can verify event order.
     */
    private static List<JsonNode> chronologicalEvents(JsonNode pageJson) {
        List<JsonNode> events = new ArrayList<>();
        for (JsonNode event : pageJson.get("events")) {
            events.add(event);
        }
        events.sort(Comparator.comparingLong(node -> node.get("seq").asLong()));
        return events;
    }

    private McpSyncClient agent(String agentId, String onBehalfOf) {
        String token = TestTokens.agent(agentId, onBehalfOf);
        String session = "injection-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> {
                                    headers.set("Authorization", "Bearer " + token);
                                    headers.set("X-Gateway-Session", session);
                                }))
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

    private HttpResponse<String> post(String path, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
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

    private static String extractApprovalId(McpSchema.CallToolResult result) {
        Object id = structured(result).get("approval_id");
        assertThat(id).asString().matches("[0-9a-f-]{36}");
        return id.toString();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
