package dev.vetogate.gateway.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.gateway.audit.AuditEvent;
import dev.vetogate.gateway.audit.AuditEventTypes;
import dev.vetogate.gateway.audit.AuditEventsPage;
import dev.vetogate.gateway.audit.AuditQuery;
import dev.vetogate.gateway.audit.AuditRepository;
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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Verifies handling of approved calls stuck in {@link ExecutionState#RUNNING}:
 * timeout transition to {@link ExecutionState#UNKNOWN}, single audit event, no automatic
 * upstream retry, and error response from {@code gateway.check_approval}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class StuckExecutionTest {

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    ApprovalRepository repository;

    @Autowired
    ApprovalService approvalService;

    @Autowired
    AuditRepository auditRepository;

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
    void stuckRunningRecordBecomesUnknownAuditedOnceAndNeverRetriesUpstream() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant oldStart = now.minus(Duration.ofMinutes(10));

        // Record stuck in RUNNING longer than default 5m timeout.
        Approval stuckPending = newPending(oldStart.minusSeconds(30), now.plus(Duration.ofMinutes(15)));
        repository.insert(stuckPending);
        assertThat(repository.decide(
                stuckPending.id(), 0, ApprovalStatus.APPROVED, "mehmet", "approved", oldStart.minusSeconds(5)))
                .isEqualTo(1);
        assertThat(repository.claimForExecution(stuckPending.id(), oldStart)).isEqualTo(1);

        // Fresh RUNNING record that has NOT exceeded the timeout must stay RUNNING.
        Approval freshPending = newPending(now.minusSeconds(30), now.plus(Duration.ofMinutes(15)));
        repository.insert(freshPending);
        assertThat(repository.decide(
                freshPending.id(), 0, ApprovalStatus.APPROVED, "mehmet", "approved", now.minusSeconds(5)))
                .isEqualTo(1);
        assertThat(repository.claimForExecution(freshPending.id(), now)).isEqualTo(1);

        // Optimistic lock rejects wrong version.
        assertThat(repository.markExecutionUnknown(stuckPending.id(), 999)).isZero();

        int upstreamCallsBefore = payments.getBean(TestUpstreams.SeenCorrelationIds.class).values().size();

        int firstSweep = approvalService.markStuckExecutionsUnknown();
        assertThat(firstSweep).isGreaterThanOrEqualTo(1);

        Approval afterFirstSweep = repository.findById(stuckPending.id()).orElseThrow();
        assertThat(afterFirstSweep.execution()).isEqualTo(ExecutionState.UNKNOWN);
        assertThat(afterFirstSweep.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(repository.findById(freshPending.id()).orElseThrow().execution()).isEqualTo(ExecutionState.RUNNING);

        // Running the job again must be idempotent and not emit a second audit event.
        approvalService.markStuckExecutionsUnknown();

        AuditEventsPage auditPage = auditRepository.search(new AuditQuery(
                AuditEventTypes.APPROVAL_EXECUTION_UNKNOWN,
                null,
                null,
                stuckPending.id(),
                null,
                null,
                null,
                null,
                10));
        assertThat(auditPage.events()).hasSize(1);
        AuditEvent event = auditPage.events().getFirst();
        assertThat(event.eventType()).isEqualTo(AuditEventTypes.APPROVAL_EXECUTION_UNKNOWN);
        assertThat(event.approvalId()).isEqualTo(stuckPending.id());
        assertThat(event.tool()).isEqualTo("payments.refund_payment");

        // gateway.check_approval returns an error telling the agent the outcome is unknown and
        // requires human reconciliation, without invoking the upstream.
        McpSyncClient client = agent("test-agent", "ayse");
        McpSchema.CallToolResult checkResult = client.tool("gateway.check_approval")
                .arguments(Map.of("approval_id", stuckPending.id().toString()))
                .call();
        assertThat(checkResult.isError()).isTrue();
        String message = text(checkResult);
        assertThat(message).containsIgnoringCase("unknown");
        assertThat(message).containsIgnoringCase("reconcil");

        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) checkResult.structuredContent();
        assertThat(structured).isNotNull();
        assertThat(structured.get("approval_id")).isEqualTo(stuckPending.id().toString());
        assertThat(structured.get("execution")).isEqualTo(ExecutionState.UNKNOWN.name());
        assertThat(structured.get("vetogate_error")).isEqualTo("execution_unknown");

        int upstreamCallsAfter = payments.getBean(TestUpstreams.SeenCorrelationIds.class).values().size();
        assertThat(upstreamCallsAfter).isEqualTo(upstreamCallsBefore);
        assertThat(repository.findById(stuckPending.id()).orElseThrow().execution()).isEqualTo(ExecutionState.UNKNOWN);
    }

    @Test
    void stuckExecutionTimeoutMustBePositive() {
        assertThatThrownBy(() -> new ApprovalProperties(
                Duration.ofMinutes(15),
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                "http://localhost:8080/approvals",
                null,
                null,
                Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("stuck-execution-timeout");

        assertThatThrownBy(() -> new ApprovalProperties(
                Duration.ofMinutes(15),
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                "http://localhost:8080/approvals",
                null,
                null,
                Duration.ofSeconds(-5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("stuck-execution-timeout");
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

    private static Approval newPending(Instant createdAt, Instant expiresAt) {
        return new Approval(
                UUID.randomUUID(),
                "payments.refund_payment",
                "payments",
                "refund_payment",
                Map.of("accountId", "ACC-STUCK", "amount", 5000),
                "test-agent",
                "ayse",
                "session-stuck-" + UUID.randomUUID(),
                UUID.randomUUID().toString(),
                "2026-12-17.test@1234567890ab",
                "high-value-refund",
                ApprovalStatus.PENDING,
                createdAt,
                expiresAt,
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
