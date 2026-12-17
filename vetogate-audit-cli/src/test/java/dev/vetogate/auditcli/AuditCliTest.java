package dev.vetogate.auditcli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Independent integration and unit tests for {@link AuditCli} against PostgreSQL (Testcontainers),
 * exported NDJSON files, and signed/unsigned checkpoints.
 */
@Testcontainers
class AuditCliTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String CHECKPOINT_SECRET = "cli-test-checkpoint-secret-0123456789";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @BeforeAll
    static void createAuditTableIndependently() throws Exception {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = conn.createStatement()) {
            st.execute("""
                    create table audit_events (
                        seq bigint primary key,
                        id uuid not null unique,
                        occurred_at timestamptz not null,
                        event_type text not null,
                        agent_id text,
                        on_behalf_of text,
                        session_id text,
                        correlation_id text,
                        tool text,
                        args_hash text,
                        decision text,
                        risk text,
                        rule_id text,
                        policy_version text,
                        approval_id uuid,
                        actor text,
                        details text not null,
                        prev_hash text not null,
                        hash text not null
                    )
                    """);
        }
    }

    @BeforeEach
    void clearTable() throws Exception {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = conn.createStatement()) {
            st.execute("truncate table audit_events");
        }
    }

    @Test
    void verifiesValidChainInPostgresAndReturnsExitZero() throws Exception {
        List<AuditRow> rows = buildValidChain(4);
        insertRows(rows);

        CliResult result = runCli(
                new String[] {
                        "verify",
                        "--jdbc-url", POSTGRES.getJdbcUrl(),
                        "--user", POSTGRES.getUsername(),
                        "--password-env", "AUDIT_DB_PASS"
                },
                Map.of("AUDIT_DB_PASS", POSTGRES.getPassword()));

        assertThat(result.exitCode()).isEqualTo(AuditCli.EXIT_VALID);
        assertThat(result.output())
                .contains("CHAIN VALID: 4 records, last seq 4, head hash " + rows.getLast().hash());
    }

    @Test
    void detectsTamperedRowInPostgresAndReturnsExitOne() throws Exception {
        List<AuditRow> rows = buildValidChain(4);
        insertRows(rows);

        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = conn.createStatement()) {
            st.executeUpdate("update audit_events set agent_id = 'tampered' where seq = 2");
        }

        CliResult result = runCli(
                new String[] {
                        "verify",
                        "--jdbc-url", POSTGRES.getJdbcUrl(),
                        "--user", POSTGRES.getUsername(),
                        "--password-env", "AUDIT_DB_PASS"
                },
                Map.of("AUDIT_DB_PASS", POSTGRES.getPassword()));

        assertThat(result.exitCode()).isEqualTo(AuditCli.EXIT_BROKEN);
        assertThat(result.output())
                .contains("CHAIN BROKEN: seq 2 (hash_mismatch)")
                .contains("expected:")
                .contains("actual:");
    }

    @Test
    void detectsDeletedRowInPostgresAsSeqGap() throws Exception {
        List<AuditRow> rows = buildValidChain(4);
        insertRows(rows);

        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = conn.createStatement()) {
            st.executeUpdate("delete from audit_events where seq = 3");
        }

        CliResult result = runCli(
                new String[] {
                        "verify",
                        "--jdbc-url", POSTGRES.getJdbcUrl(),
                        "--user", POSTGRES.getUsername(),
                        "--password-env", "AUDIT_DB_PASS"
                },
                Map.of("AUDIT_DB_PASS", POSTGRES.getPassword()));

        assertThat(result.exitCode()).isEqualTo(AuditCli.EXIT_BROKEN);
        assertThat(result.output()).contains("CHAIN BROKEN: seq 3 (seq_gap)");
    }

    @Test
    void verifiesNdjsonFileAndDetectsTampering(@TempDir Path tempDir) throws Exception {
        List<AuditRow> rows = buildValidChain(3);
        Path ndjson = tempDir.resolve("audit.ndjson");
        writeNdjson(ndjson, rows);

        CliResult valid = runCli(new String[] { "verify", "--file", ndjson.toString() }, Map.of());
        assertThat(valid.exitCode()).isEqualTo(AuditCli.EXIT_VALID);
        assertThat(valid.output())
                .contains("CHAIN VALID: 3 records, last seq 3, head hash " + rows.getLast().hash());

        // Tamper with detailsRaw of record 2.
        List<String> lines = new ArrayList<>(Files.readAllLines(ndjson, StandardCharsets.UTF_8));
        String tamperedLine = lines.get(1).replace("\\\"step\\\":2", "\\\"step\\\":999");
        assertThat(tamperedLine).isNotEqualTo(lines.get(1));
        lines.set(1, tamperedLine);
        Files.write(ndjson, lines, StandardCharsets.UTF_8);

        CliResult broken = runCli(new String[] { "verify", "--file", ndjson.toString() }, Map.of());
        assertThat(broken.exitCode()).isEqualTo(AuditCli.EXIT_BROKEN);
        assertThat(broken.output()).contains("CHAIN BROKEN: seq 2 (hash_mismatch)");
    }

    @Test
    void verifiesSignedCheckpointsAndReturnsExitTwoOnMismatch(@TempDir Path tempDir) throws Exception {
        List<AuditRow> rows = buildValidChain(4);
        Path ndjson = tempDir.resolve("audit.ndjson");
        writeNdjson(ndjson, rows);

        AuditRow third = rows.get(2);
        String createdAt = "2026-12-18T12:00:00.123456Z";
        String validSig = ChainHash.computeCheckpointSignature(
                CHECKPOINT_SECRET, third.seq(), third.hash(), createdAt);

        Path validCp = tempDir.resolve("valid-checkpoints.jsonl");
        Files.writeString(validCp, checkpointJson(third.seq(), third.hash(), third.occurredAt(), createdAt, validSig)
                + "\n", StandardCharsets.UTF_8);

        CliResult ok = runCli(
                new String[] {
                        "verify",
                        "--file", ndjson.toString(),
                        "--checkpoint", validCp.toString(),
                        "--checkpoint-secret-env", "CP_SECRET"
                },
                Map.of("CP_SECRET", CHECKPOINT_SECRET));
        assertThat(ok.exitCode()).isEqualTo(AuditCli.EXIT_VALID);

        // Wrong secret -> signature mismatch -> exit 2.
        CliResult badSecret = runCli(
                new String[] {
                        "verify",
                        "--file", ndjson.toString(),
                        "--checkpoint", validCp.toString(),
                        "--checkpoint-secret-env", "CP_SECRET"
                },
                Map.of("CP_SECRET", "wrong-secret"));
        assertThat(badSecret.exitCode()).isEqualTo(AuditCli.EXIT_CHECKPOINT_MISMATCH);
        assertThat(badSecret.output()).contains("CHECKPOINT MISMATCH");

        // Mismatched hash at seq 3 -> exit 2.
        String wrongHash = "f".repeat(64);
        Path wrongHashCp = tempDir.resolve("wrong-hash.jsonl");
        Files.writeString(wrongHashCp,
                checkpointJson(third.seq(), wrongHash, third.occurredAt(), createdAt, null) + "\n",
                StandardCharsets.UTF_8);

        CliResult hashMismatch = runCli(
                new String[] { "verify", "--file", ndjson.toString(), "--checkpoint", wrongHashCp.toString() },
                Map.of());
        assertThat(hashMismatch.exitCode()).isEqualTo(AuditCli.EXIT_CHECKPOINT_MISMATCH);
        assertThat(hashMismatch.output()).contains("CHECKPOINT MISMATCH");

        // Checkpoint beyond chain tail (truncated chain) -> exit 2.
        Path futureCp = tempDir.resolve("future.jsonl");
        Files.writeString(futureCp,
                checkpointJson(99L, wrongHash, third.occurredAt(), createdAt, null) + "\n",
                StandardCharsets.UTF_8);

        CliResult truncated = runCli(
                new String[] { "verify", "--file", ndjson.toString(), "--checkpoint", futureCp.toString() },
                Map.of());
        assertThat(truncated.exitCode()).isEqualTo(AuditCli.EXIT_CHECKPOINT_MISMATCH);
        assertThat(truncated.output()).contains("CHECKPOINT MISMATCH");
    }

    @Test
    void returnsExit64OnUsageErrorsAndDirectPasswordFlag() {
        assertThat(runCli(new String[] {}, Map.of()).exitCode()).isEqualTo(AuditCli.EXIT_USAGE);
        assertThat(runCli(new String[] { "unknown" }, Map.of()).exitCode()).isEqualTo(AuditCli.EXIT_USAGE);
        assertThat(runCli(new String[] { "verify", "--password", "secret" }, Map.of()).exitCode())
                .isEqualTo(AuditCli.EXIT_USAGE);
        assertThat(runCli(new String[] {
                "verify", "--jdbc-url", "jdbc:postgresql://localhost/db", "--user", "u", "--password-env", "MISSING"
        }, Map.of()).exitCode()).isEqualTo(AuditCli.EXIT_USAGE);
        assertThat(runCli(new String[] {
                "verify", "--file", "a.ndjson", "--jdbc-url", "jdbc:postgresql://localhost/db",
                "--user", "u", "--password-env", "P"
        }, Map.of("P", "x")).exitCode()).isEqualTo(AuditCli.EXIT_USAGE);
        assertThat(runCli(new String[] {
                "verify", "--file", "a.ndjson", "--checkpoint-secret-env", "S"
        }, Map.of("S", "x")).exitCode()).isEqualTo(AuditCli.EXIT_USAGE);
    }

    private static List<AuditRow> buildValidChain(int count) {
        List<AuditRow> rows = new ArrayList<>(count);
        String prevHash = ChainHash.GENESIS_PREV_HASH;
        Instant base = Instant.parse("2026-12-18T10:00:00.123456Z").truncatedTo(ChronoUnit.MICROS);
        for (int i = 1; i <= count; i++) {
            String id = UUID.randomUUID().toString();
            Instant occurredAt = base.plusSeconds(i);
            String detailsRaw = "{\"note\":\"utf8-işlem-" + i + "\",\"step\":" + i + "}";
            String approvalId = i == 2 ? UUID.randomUUID().toString() : null;
            AuditRow unsigned = new AuditRow(
                    i,
                    id,
                    occurredAt,
                    "tool_call.forwarded",
                    "agent-" + i,
                    i % 2 == 0 ? null : "user-" + i,
                    "sess-" + i,
                    "corr-" + i,
                    "payments.get_balance",
                    String.format("%064x", i),
                    "ALLOW",
                    "LOW",
                    "read-only",
                    "2026-12-18.test@1234567890ab",
                    approvalId,
                    i == 2 ? "approver-1" : null,
                    detailsRaw,
                    prevHash,
                    "placeholder");
            String hash = ChainHash.computeHash(unsigned);
            AuditRow signed = new AuditRow(
                    unsigned.seq(),
                    unsigned.id(),
                    unsigned.occurredAt(),
                    unsigned.eventType(),
                    unsigned.agentId(),
                    unsigned.onBehalfOf(),
                    unsigned.sessionId(),
                    unsigned.correlationId(),
                    unsigned.tool(),
                    unsigned.argsHash(),
                    unsigned.decision(),
                    unsigned.risk(),
                    unsigned.ruleId(),
                    unsigned.policyVersion(),
                    unsigned.approvalId(),
                    unsigned.actor(),
                    unsigned.detailsRaw(),
                    prevHash,
                    hash);
            rows.add(signed);
            prevHash = hash;
        }
        return rows;
    }

    private static void insertRows(List<AuditRow> rows) throws Exception {
        String sql = """
                insert into audit_events (
                    seq, id, occurred_at, event_type,
                    agent_id, on_behalf_of, session_id, correlation_id,
                    tool, args_hash, decision, risk, rule_id, policy_version,
                    approval_id, actor, details, prev_hash, hash
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AuditRow r : rows) {
                ps.setLong(1, r.seq());
                ps.setObject(2, UUID.fromString(r.id()));
                ps.setObject(3, OffsetDateTime.ofInstant(r.occurredAt(), ZoneOffset.UTC));
                ps.setString(4, r.eventType());
                ps.setString(5, r.agentId());
                ps.setString(6, r.onBehalfOf());
                ps.setString(7, r.sessionId());
                ps.setString(8, r.correlationId());
                ps.setString(9, r.tool());
                ps.setString(10, r.argsHash());
                ps.setString(11, r.decision());
                ps.setString(12, r.risk());
                ps.setString(13, r.ruleId());
                ps.setString(14, r.policyVersion());
                if (r.approvalId() == null) {
                    ps.setNull(15, Types.OTHER);
                }
                else {
                    ps.setObject(15, UUID.fromString(r.approvalId()));
                }
                ps.setString(16, r.actor());
                ps.setString(17, r.detailsRaw());
                ps.setString(18, r.prevHash());
                ps.setString(19, r.hash());
                ps.executeUpdate();
            }
        }
    }

    private static void writeNdjson(Path path, List<AuditRow> rows) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (AuditRow r : rows) {
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("seq", r.seq());
            obj.put("id", r.id());
            obj.put("occurredAt", r.occurredAt().toString());
            obj.put("eventType", r.eventType());
            obj.put("agentId", r.agentId());
            obj.put("onBehalfOf", r.onBehalfOf());
            obj.put("sessionId", r.sessionId());
            obj.put("correlationId", r.correlationId());
            obj.put("tool", r.tool());
            obj.put("argsHash", r.argsHash());
            obj.put("decision", r.decision());
            obj.put("risk", r.risk());
            obj.put("ruleId", r.ruleId());
            obj.put("policyVersion", r.policyVersion());
            obj.put("approvalId", r.approvalId());
            obj.put("actor", r.actor());
            obj.put("detailsRaw", r.detailsRaw());
            obj.put("prevHash", r.prevHash());
            obj.put("hash", r.hash());
            sb.append(JSON.writeValueAsString(obj)).append('\n');
        }
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String checkpointJson(
            long seq,
            String hash,
            Instant occurredAt,
            String createdAt,
            String signature) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("seq", seq);
        obj.put("hash", hash);
        obj.put("occurredAt", occurredAt.toString());
        obj.put("createdAt", createdAt);
        obj.put("signature", signature);
        return JSON.writeValueAsString(obj);
    }

    private static CliResult runCli(String[] args, Map<String, String> env) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int code = AuditCli.run(args, new PrintStream(baos, true, StandardCharsets.UTF_8), env);
        return new CliResult(code, baos.toString(StandardCharsets.UTF_8));
    }

    private record CliResult(int exitCode, String output) {
    }
}
