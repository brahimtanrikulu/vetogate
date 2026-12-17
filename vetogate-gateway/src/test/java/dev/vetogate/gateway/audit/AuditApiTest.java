package dev.vetogate.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.auditcli.AuditCli;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * REST API tests for {@code /api/audit/**}, signed checkpoint file generation, and cross-verification
 * of the gateway's chain using the independent {@code vetogate-audit-cli}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class AuditApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String CHECKPOINT_SECRET = "test-checkpoint-hmac-secret-0123456789";

    @TempDir
    static Path tempDir;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    AuditLog auditLog;

    @Autowired
    AuditCheckpointService checkpointService;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void configureCheckpoint(DynamicPropertyRegistry registry) {
        registry.add("vetogate.audit.checkpoint.file", () -> tempDir.resolve("checkpoints.jsonl").toString());
        registry.add("vetogate.audit.checkpoint.secret", () -> CHECKPOINT_SECRET);
    }

    @BeforeEach
    @AfterEach
    void cleanState() throws IOException {
        jdbc.sql("truncate table audit_events").update();
        Files.deleteIfExists(tempDir.resolve("checkpoints.jsonl"));
        Files.deleteIfExists(tempDir.resolve("export.ndjson"));
    }

    @Test
    void endpointsRequireAuditScope() throws Exception {
        for (String path : List.of("/api/audit/events", "/api/audit/verify",
                "/api/audit/checkpoint", "/api/audit/export")) {
            assertThat(get(path, null).statusCode()).isEqualTo(401);

            HttpResponse<String> agentRes = get(path, TestTokens.agent("plain-agent"));
            assertThat(agentRes.statusCode()).isEqualTo(403);
            assertThat(agentRes.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

            assertThat(get(path, TestTokens.approver("approver-only")).statusCode()).isEqualTo(403);
            assertThat(get(path, TestTokens.admin("admin-only")).statusCode()).isEqualTo(403);
        }
    }

    @Test
    void checkpointReturns404OnEmptyChainAnd200WithSignatureWhenPopulated() throws Exception {
        String auditToken = TestTokens.auditor("auditor-1");

        HttpResponse<String> emptyRes = get("/api/audit/checkpoint", auditToken);
        assertThat(emptyRes.statusCode()).isEqualTo(404);
        assertThat(emptyRes.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));
        assertThat(checkpointService.writeCheckpoint()).isEmpty();
        assertThat(tempDir.resolve("checkpoints.jsonl")).doesNotExist();

        AuditRecord first = appendEvent(AuditEventTypes.TOOL_CALL_FORWARDED, "agent-a", "payments.get_balance",
                null, "corr-1");
        AuditRecord second = appendEvent(AuditEventTypes.TOOL_CALL_COMPLETED, "agent-a", "payments.get_balance",
                null, "corr-1");
        assertThat(first.seq()).isEqualTo(1L);
        assertThat(second.seq()).isEqualTo(2L);

        HttpResponse<String> res = get("/api/audit/checkpoint", auditToken);
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(res.body());
        assertThat(body.get("seq").asLong()).isEqualTo(2L);
        assertThat(body.get("hash").asString()).isEqualTo(second.hash());
        assertThat(body.get("occurredAt").asString()).isNotBlank();
        Instant createdAt = Instant.parse(body.get("createdAt").asString());
        String expectedSignature = AuditHash.signCheckpoint(CHECKPOINT_SECRET, 2L, second.hash(), createdAt);
        assertThat(body.get("signature").asString()).isEqualTo(expectedSignature);

        AuditCheckpoint written = checkpointService.writeCheckpoint().orElseThrow();
        Path checkpointFile = tempDir.resolve("checkpoints.jsonl");
        assertThat(checkpointFile).exists();
        List<String> lines = Files.readAllLines(checkpointFile, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(1);
        JsonNode fileLine = JSON.readTree(lines.getFirst());
        assertThat(fileLine.get("seq").asLong()).isEqualTo(written.seq());
        assertThat(fileLine.get("hash").asString()).isEqualTo(written.hash());
        assertThat(fileLine.get("signature").asString()).isEqualTo(written.signature());
    }

    @Test
    void eventsEndpointSupportsFiltersCursorPagingAndValidation() throws Exception {
        String auditToken = TestTokens.auditor("auditor-1");
        UUID approvalId = UUID.randomUUID();
        Instant beforeAll = Instant.now().minusSeconds(5);

        appendEvent(AuditEventTypes.TOOL_CALL_DENIED, "agent-1", "db.delete_customer", null, "corr-1");
        appendEvent(AuditEventTypes.TOOL_CALL_FORWARDED, "agent-1", "payments.get_balance", null, "corr-2");
        appendEvent(AuditEventTypes.TOOL_CALL_COMPLETED, "agent-1", "payments.get_balance", null, "corr-2");
        appendEvent(AuditEventTypes.APPROVAL_REQUESTED, "agent-2", "payments.refund_payment", approvalId, "corr-3");
        appendEvent(AuditEventTypes.APPROVAL_APPROVED, "agent-2", "payments.refund_payment", approvalId, "corr-3");
        appendEvent(AuditEventTypes.APPROVAL_EXECUTED, "agent-2", "payments.refund_payment", approvalId, "corr-3");
        appendEvent(AuditEventTypes.CIRCUIT_RESET, null, null, null, null);

        Instant afterAll = Instant.now().plusSeconds(5);

        // Cursor paging: 7 events with limit=3 -> 3, 3, 1.
        JsonNode page1 = JSON.readTree(get("/api/audit/events?limit=3", auditToken).body());
        assertThat(page1.get("events")).hasSize(3);
        assertThat(page1.get("events").get(0).get("seq").asLong()).isEqualTo(7L);
        assertThat(page1.get("events").get(2).get("seq").asLong()).isEqualTo(5L);
        assertThat(page1.get("nextBeforeSeq").asLong()).isEqualTo(5L);
        // Null fields must be explicitly serialized as null.
        JsonNode circuitEvent = page1.get("events").get(0);
        assertThat(circuitEvent.has("agentId")).isTrue();
        assertThat(circuitEvent.get("agentId").isNull()).isTrue();
        assertThat(circuitEvent.has("tool")).isTrue();
        assertThat(circuitEvent.get("tool").isNull()).isTrue();

        JsonNode page2 = JSON.readTree(get("/api/audit/events?beforeSeq=5&limit=3", auditToken).body());
        assertThat(page2.get("events")).hasSize(3);
        assertThat(page2.get("events").get(0).get("seq").asLong()).isEqualTo(4L);
        assertThat(page2.get("events").get(2).get("seq").asLong()).isEqualTo(2L);
        assertThat(page2.get("nextBeforeSeq").asLong()).isEqualTo(2L);

        JsonNode page3 = JSON.readTree(get("/api/audit/events?beforeSeq=2&limit=3", auditToken).body());
        assertThat(page3.get("events")).hasSize(1);
        assertThat(page3.get("events").get(0).get("seq").asLong()).isEqualTo(1L);
        assertThat(page3.has("nextBeforeSeq")).isTrue();
        assertThat(page3.get("nextBeforeSeq").isNull()).isTrue();

        // Filters
        JsonNode byType = JSON.readTree(get("/api/audit/events?type=tool_call.denied", auditToken).body());
        assertThat(byType.get("events")).hasSize(1);
        assertThat(byType.get("events").get(0).get("seq").asLong()).isEqualTo(1L);

        JsonNode byAgentAndTool = JSON.readTree(
                get("/api/audit/events?agent=agent-1&tool=payments.get_balance", auditToken).body());
        assertThat(byAgentAndTool.get("events")).hasSize(2);

        JsonNode byApproval = JSON.readTree(get("/api/audit/events?approvalId=" + approvalId, auditToken).body());
        assertThat(byApproval.get("events")).hasSize(3);

        JsonNode byCorrelation = JSON.readTree(get("/api/audit/events?correlationId=corr-2", auditToken).body());
        assertThat(byCorrelation.get("events")).hasSize(2);

        JsonNode byTimeRange = JSON.readTree(
                get("/api/audit/events?from=" + beforeAll + "&to=" + afterAll, auditToken).body());
        assertThat(byTimeRange.get("events")).hasSize(7);

        // Invalid parameters -> 400 ProblemDetail
        for (String badPath : List.of(
                "/api/audit/events?type=unknown.event",
                "/api/audit/events?approvalId=not-a-uuid",
                "/api/audit/events?from=not-a-timestamp",
                "/api/audit/events?to=not-a-timestamp",
                "/api/audit/events?from=" + afterAll + "&to=" + beforeAll,
                "/api/audit/events?limit=0",
                "/api/audit/events?limit=201",
                "/api/audit/events?beforeSeq=0",
                "/api/audit/export?fromSeq=0")) {
            HttpResponse<String> bad = get(badPath, auditToken);
            assertThat(bad.statusCode()).as("Expected 400 for %s", badPath).isEqualTo(400);
            assertThat(bad.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));
        }
    }

    @Test
    void verifyAndExportWorkAndCrossVerifyWithIndependentCli() throws Exception {
        String auditToken = TestTokens.auditor("auditor-1");
        UUID approvalId = UUID.randomUUID();
        appendEvent(AuditEventTypes.TOOL_CALL_FORWARDED, "agent-x", "payments.get_balance", null, "c-1");
        appendEvent(AuditEventTypes.TOOL_CALL_COMPLETED, "agent-x", "payments.get_balance", null, "c-1");
        appendEvent(AuditEventTypes.APPROVAL_REQUESTED, "agent-x", "payments.refund_payment", approvalId, "c-2");
        appendEvent(AuditEventTypes.APPROVAL_APPROVED, "agent-x", "payments.refund_payment", approvalId, "c-2");
        AuditRecord head = appendEvent(AuditEventTypes.APPROVAL_EXECUTED, "agent-x",
                "payments.refund_payment", approvalId, "c-2");

        HttpResponse<String> verifyRes = get("/api/audit/verify", auditToken);
        assertThat(verifyRes.statusCode()).isEqualTo(200);
        JsonNode verifyJson = JSON.readTree(verifyRes.body());
        assertThat(verifyJson.get("valid").booleanValue()).isTrue();
        assertThat(verifyJson.get("checked").asLong()).isEqualTo(5L);
        assertThat(verifyJson.get("lastSeq").asLong()).isEqualTo(5L);
        assertThat(verifyJson.get("headHash").asString()).isEqualTo(head.hash());
        assertThat(verifyJson.get("brokenAt").isNull()).isTrue();
        assertThat(verifyJson.get("verifiedAt").asString()).isNotBlank();

        HttpResponse<String> exportRes = get("/api/audit/export", auditToken);
        assertThat(exportRes.statusCode()).isEqualTo(200);
        assertThat(exportRes.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/x-ndjson"));
        List<String> exportedLines = exportRes.body().lines().filter(l -> !l.isBlank()).toList();
        assertThat(exportedLines).hasSize(5);
        assertThat(JSON.readTree(exportedLines.getFirst()).get("detailsRaw").isString()).isTrue();

        HttpResponse<String> partialExport = get("/api/audit/export?fromSeq=3", auditToken);
        assertThat(partialExport.statusCode()).isEqualTo(200);
        assertThat(partialExport.body().lines().filter(l -> !l.isBlank()).toList()).hasSize(3);

        // Persist exported NDJSON and signed checkpoint, then cross-verify with independent CLI.
        Path exportFile = tempDir.resolve("export.ndjson");
        Files.writeString(exportFile, exportRes.body(), StandardCharsets.UTF_8);
        checkpointService.writeCheckpoint().orElseThrow();
        Path checkpointFile = tempDir.resolve("checkpoints.jsonl");

        ByteArrayOutputStream fileOut = new ByteArrayOutputStream();
        int fileExit = AuditCli.run(
                new String[] {
                        "verify",
                        "--file", exportFile.toString(),
                        "--checkpoint", checkpointFile.toString(),
                        "--checkpoint-secret-env", "CP_SECRET"
                },
                new PrintStream(fileOut, true, StandardCharsets.UTF_8),
                Map.of("CP_SECRET", CHECKPOINT_SECRET));
        String fileOutput = fileOut.toString(StandardCharsets.UTF_8);
        assertThat(fileExit).as("CLI file verify output: %s", fileOutput).isZero();
        assertThat(fileOutput).contains("CHAIN VALID: 5 records, last seq 5, head hash " + head.hash());

        // Cross-verify directly against Postgres via independent CLI.
        PostgreSQLContainer pg = PostgresTestConfig.container();
        ByteArrayOutputStream dbOut = new ByteArrayOutputStream();
        int dbExit = AuditCli.run(
                new String[] {
                        "verify",
                        "--jdbc-url", pg.getJdbcUrl(),
                        "--user", pg.getUsername(),
                        "--password-env", "PG_PASS",
                        "--checkpoint", checkpointFile.toString(),
                        "--checkpoint-secret-env", "CP_SECRET"
                },
                new PrintStream(dbOut, true, StandardCharsets.UTF_8),
                Map.of("PG_PASS", pg.getPassword(), "CP_SECRET", CHECKPOINT_SECRET));
        String dbOutput = dbOut.toString(StandardCharsets.UTF_8);
        assertThat(dbExit).as("CLI DB verify output: %s", dbOutput).isZero();
        assertThat(dbOutput).contains("CHAIN VALID: 5 records, last seq 5, head hash " + head.hash());
    }

    private AuditRecord appendEvent(
            String eventType,
            String agentId,
            String tool,
            UUID approvalId,
            String correlationId) {
        AuditEntry.Builder builder = AuditEntry.builder(eventType)
                .tool(tool)
                .approvalId(approvalId)
                .correlationId(correlationId)
                .detail("note", "event-" + eventType)
                .detail("unicode", "çğıöşü");
        if (agentId != null) {
            builder.caller(new CallerContext(agentId, "ayse", "sess-api",
                    correlationId == null ? "corr-default" : correlationId));
        }
        return auditLog.append(builder.build());
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Accept", "*/*")
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
