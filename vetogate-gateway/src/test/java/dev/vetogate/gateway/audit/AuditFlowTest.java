package dev.vetogate.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalRepository;
import dev.vetogate.gateway.approval.ApprovalService;
import dev.vetogate.gateway.approval.ApprovalStatus;
import dev.vetogate.gateway.approval.ExecutionState;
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
 * End-to-end MCP flow audit tests: DENY, LOW forward+complete, HIGH approval request/approve/execute,
 * approval reject/expire, loop rejection, circuit reset, and verification that no raw arguments
 * appear in any audit record.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-budget-test.yml",
        "vetogate.approval.sync-wait=150ms",
        "vetogate.budget.loop.threshold=3",
        "vetogate.budget.loop.window=60s",
        "vetogate.budget.loop.cooldown=5m"
})
class AuditFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    AuditRepository auditRepository;

    @Autowired
    AuditVerifier auditVerifier;

    @Autowired
    ApprovalRepository approvalRepository;

    @Autowired
    ApprovalService approvalService;

    @Autowired
    JdbcClient jdbc;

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

    @BeforeEach
    @AfterEach
    void resetAuditTable() {
        jdbc.sql("truncate table audit_events").update();
    }

    @Test
    void mcpFlowsRecordAllExpectedEventsWithoutLeakingRawArguments() throws Exception {
        String secretDenyAccount = "SECRET-ACCT-DENY-" + UUID.randomUUID();
        String secretLowAccount = "SECRET-ACCT-LOW-" + UUID.randomUUID();
        String secretHighAccount = "SECRET-ACCT-HIGH-" + UUID.randomUUID();
        String secretLoopAccount = "SECRET-ACCT-LOOP-" + UUID.randomUUID();
        double secretDenyAmount = -4242.17;
        double secretHighAmount = 54321.89;

        String agentId = "audit-flow-agent-" + UUID.randomUUID();
        String userId = "audit-flow-user-" + UUID.randomUUID();
        McpSyncClient client = agent(agentId, userId);

        // 1. Policy DENY -> tool_call.denied
        McpSchema.CallToolResult denied = client.tool("payments.refund_payment")
                .arguments(Map.of("accountId", secretDenyAccount, "amount", secretDenyAmount))
                .call();
        assertThat(denied.isError()).isTrue();

        // 2. LOW call -> tool_call.forwarded + tool_call.completed (with result_hash)
        McpSchema.CallToolResult lowResult = client.tool("payments.get_balance")
                .arguments(Map.of("accountId", secretLowAccount))
                .call();
        assertThat(lowResult.isError()).isNotEqualTo(Boolean.TRUE);

        // 3. HIGH call -> approval.requested, REST approve -> approval.approved, check_approval -> approval.executed
        McpSchema.CallToolResult pending = client.tool("payments.refund_payment")
                .arguments(Map.of("accountId", secretHighAccount, "amount", secretHighAmount))
                .call();
        assertThat(pending.isError()).isTrue();
        UUID approvalId = UUID.fromString(structured(pending).get("approval_id").toString());

        HttpResponse<String> approveRes = post(
                "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("auditor-approver"),
                "{\"reason\":\"Verified by finance\"}");
        assertThat(approveRes.statusCode()).isEqualTo(200);

        McpSchema.CallToolResult executed = client.tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId.toString()))
                .call();
        assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);

        // 4. Loop rejection -> tool_call.rejected, then circuit reset -> circuit.reset
        String loopAgentId = "audit-loop-agent-" + UUID.randomUUID();
        String loopUserId = "audit-loop-user-" + UUID.randomUUID();
        McpSyncClient loopClient = agent(loopAgentId, loopUserId);
        for (int i = 0; i < 2; i++) {
            assertThat(loopClient.tool("payments.get_balance")
                    .arguments(Map.of("accountId", secretLoopAccount))
                    .call().isError()).isNotEqualTo(Boolean.TRUE);
        }
        McpSchema.CallToolResult loopRejected = loopClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", secretLoopAccount))
                .call();
        assertThat(loopRejected.isError()).isTrue();
        assertThat(structured(loopRejected).get("vetogate_error")).isEqualTo("loop_detected");

        String adminToken = TestTokens.admin("ops-admin");
        HttpResponse<String> circuitsRes = get("/api/circuits", adminToken);
        assertThat(circuitsRes.statusCode()).isEqualTo(200);
        String circuitId = null;
        for (JsonNode node : JSON.readTree(circuitsRes.body())) {
            if (loopAgentId.equals(node.path("agentId").asString(""))
                    && "payments.get_balance".equals(node.path("tool").asString(""))) {
                circuitId = node.path("id").asString("");
                break;
            }
        }
        assertThat(circuitId).isNotBlank();
        HttpResponse<String> resetRes = delete("/api/circuits/" + circuitId, adminToken);
        assertThat(resetRes.statusCode()).isEqualTo(204);

        // Verify all recorded events via AuditRepository
        List<AuditEvent> events = auditRepository.search(
                new AuditQuery(null, null, null, null, null, null, null, null, 200)).events();

        AuditEvent deniedEvent = findSingle(events, AuditEventTypes.TOOL_CALL_DENIED);
        assertThat(deniedEvent.agentId()).isEqualTo(agentId);
        assertThat(deniedEvent.tool()).isEqualTo("payments.refund_payment");
        assertThat(deniedEvent.decision()).isEqualTo("DENY");
        assertThat(deniedEvent.ruleId()).isEqualTo("deny-negative-refund");
        assertThat(deniedEvent.policyVersion()).isNotBlank();
        assertThat(deniedEvent.argsHash()).matches("[0-9a-f]{64}");
        assertThat(deniedEvent.details().get("reason")).asString().isNotBlank();

        AuditEvent lowForwarded = events.stream()
                .filter(e -> AuditEventTypes.TOOL_CALL_FORWARDED.equals(e.eventType())
                        && agentId.equals(e.agentId()))
                .findFirst().orElseThrow();
        assertThat(lowForwarded.decision()).isEqualTo("ALLOW");
        assertThat(lowForwarded.risk()).isEqualTo("LOW");
        assertThat(lowForwarded.ruleId()).isEqualTo("read-only");
        assertThat(lowForwarded.argsHash()).matches("[0-9a-f]{64}");

        AuditEvent lowCompleted = events.stream()
                .filter(e -> AuditEventTypes.TOOL_CALL_COMPLETED.equals(e.eventType())
                        && agentId.equals(e.agentId()))
                .findFirst().orElseThrow();
        assertThat(lowCompleted.details().get("is_error")).isEqualTo(false);
        assertThat(lowCompleted.details().get("result_hash")).asString().matches("[0-9a-f]{64}");
        assertThat(((Number) lowCompleted.details().get("duration_ms")).longValue()).isGreaterThanOrEqualTo(0L);

        AuditEvent requestedEvent = findSingle(events, AuditEventTypes.APPROVAL_REQUESTED);
        assertThat(requestedEvent.approvalId()).isEqualTo(approvalId);
        assertThat(requestedEvent.risk()).isEqualTo("HIGH");
        assertThat(requestedEvent.ruleId()).isEqualTo("high-value-refund");
        assertThat(requestedEvent.argsHash()).matches("[0-9a-f]{64}");

        AuditEvent approvedEvent = findSingle(events, AuditEventTypes.APPROVAL_APPROVED);
        assertThat(approvedEvent.approvalId()).isEqualTo(approvalId);
        assertThat(approvedEvent.actor()).isEqualTo("auditor-approver");
        assertThat(approvedEvent.details().get("reason")).isEqualTo("Verified by finance");

        AuditEvent executedEvent = findSingle(events, AuditEventTypes.APPROVAL_EXECUTED);
        assertThat(executedEvent.approvalId()).isEqualTo(approvalId);
        assertThat(executedEvent.details().get("is_error")).isEqualTo(false);
        assertThat(executedEvent.details().get("result_hash")).asString().matches("[0-9a-f]{64}");
        assertThat(((Number) executedEvent.details().get("duration_ms")).longValue()).isGreaterThanOrEqualTo(0L);

        // gateway.check_approval is never logged as its own tool call.
        assertThat(events).noneMatch(e -> "gateway.check_approval".equals(e.tool()));

        AuditEvent rejectedEvent = findSingle(events, AuditEventTypes.TOOL_CALL_REJECTED);
        assertThat(rejectedEvent.agentId()).isEqualTo(loopAgentId);
        assertThat(rejectedEvent.details().get("vetogate_error")).isEqualTo("loop_detected");

        AuditEvent circuitResetEvent = findSingle(events, AuditEventTypes.CIRCUIT_RESET);
        assertThat(circuitResetEvent.actor()).isEqualTo("ops-admin");
        assertThat(circuitResetEvent.details().get("circuit_id")).isEqualTo(circuitId);

        // Raw argument values must never appear anywhere in any audit record.
        HttpResponse<String> exported = get("/api/audit/export", TestTokens.auditor("sec-auditor"));
        assertThat(exported.statusCode()).isEqualTo(200);
        String exportBody = exported.body();
        assertThat(exportBody)
                .doesNotContain(secretDenyAccount)
                .doesNotContain(secretLowAccount)
                .doesNotContain(secretHighAccount)
                .doesNotContain(secretLoopAccount)
                .doesNotContain(Double.toString(secretDenyAmount))
                .doesNotContain(Double.toString(secretHighAmount));

        // Entire chain must verify cleanly.
        assertThat(auditVerifier.verify().valid()).isTrue();
    }

    @Test
    void approvalRejectionAndExpirationEmitAuditEvents() throws Exception {
        String agentId = "reject-expire-agent-" + UUID.randomUUID();
        McpSyncClient client = agent(agentId, "user-" + UUID.randomUUID());

        McpSchema.CallToolResult pending = client.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "SECRET-REJ-1111", "amount", 9000))
                .call();
        UUID rejectedApprovalId = UUID.fromString(structured(pending).get("approval_id").toString());

        HttpResponse<String> rejectRes = post(
                "/api/approvals/" + rejectedApprovalId + "/reject",
                TestTokens.approver("risk-officer"),
                "{\"reason\":\"Suspicious amount\"}");
        assertThat(rejectRes.statusCode()).isEqualTo(200);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID expiredApprovalId = UUID.randomUUID();
        approvalRepository.insert(new Approval(
                expiredApprovalId,
                "payments.refund_payment",
                "payments",
                "refund_payment",
                Map.of("accountId", "SECRET-EXP-2222", "amount", 8000),
                agentId,
                "ayse",
                "sess-exp",
                "corr-exp",
                "2026-12-18.budget-test@test",
                "high-value-refund",
                ApprovalStatus.PENDING,
                now.minusSeconds(300),
                now.minusSeconds(60),
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0));

        int expiredCount = approvalService.expireDue();
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);

        List<AuditEvent> events = auditRepository.search(
                new AuditQuery(null, null, null, null, null, null, null, null, 200)).events();

        AuditEvent rejectedAudit = findSingle(events, AuditEventTypes.APPROVAL_REJECTED);
        assertThat(rejectedAudit.approvalId()).isEqualTo(rejectedApprovalId);
        assertThat(rejectedAudit.actor()).isEqualTo("risk-officer");
        assertThat(rejectedAudit.details().get("reason")).isEqualTo("Suspicious amount");

        AuditEvent expiredAudit = events.stream()
                .filter(e -> AuditEventTypes.APPROVAL_EXPIRED.equals(e.eventType())
                        && expiredApprovalId.equals(e.approvalId()))
                .findFirst().orElseThrow();
        assertThat(expiredAudit.approvalId()).isEqualTo(expiredApprovalId);
        assertThat(auditVerifier.verify().valid()).isTrue();
    }

    private static AuditEvent findSingle(List<AuditEvent> events, String eventType) {
        List<AuditEvent> matches = events.stream()
                .filter(e -> eventType.equals(e.eventType()))
                .toList();
        assertThat(matches).as("Expected single %s event", eventType).hasSize(1);
        return matches.getFirst();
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
                .header("Accept", "*/*")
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
