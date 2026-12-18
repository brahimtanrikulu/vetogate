package dev.vetogate.gateway.approval;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import io.modelcontextprotocol.modern.McpSchema;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL repository for the {@code approvals} table ({@link JdbcClient}).
 * <p>
 * All state transitions use a single conditional {@code UPDATE ... WHERE} statement;
 * 0 affected rows means the transition was rejected (race-safe). Timestamps are passed
 * as parameters from the application {@code Clock} rather than the database {@code now()} function.
 */
@Repository
@DependsOn("vetogateSchemaMigrator")
public class ApprovalRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final String SELECT_COLUMNS = """
            id, tool, upstream, upstream_tool, arguments,
            agent_id, on_behalf_of, session_id, correlation_id,
            policy_version, rule_id, status,
            created_at, expires_at, decided_at, decided_by, decision_reason,
            execution, result, executed_at, version, tenant_id
            """;

    private final JdbcClient jdbc;

    private final JsonMapper jsonMapper;

    public ApprovalRepository(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    /** Inserts a new approval record. */
    public void insert(Approval approval) {
        Objects.requireNonNull(approval, "approval");
        String argumentsJson = jsonMapper.writeValueAsString(approval.arguments());
        String resultJson = approval.result() == null ? null : jsonMapper.writeValueAsString(approval.result());
        Instant executionStartedAt = approval.execution() == ExecutionState.RUNNING
                ? (approval.decidedAt() != null ? approval.decidedAt() : approval.createdAt())
                : null;
        jdbc.sql("""
                insert into approvals (
                    id, tool, upstream, upstream_tool, arguments,
                    agent_id, on_behalf_of, session_id, correlation_id,
                    policy_version, rule_id, status,
                    created_at, expires_at, decided_at, decided_by, decision_reason,
                    execution, execution_started_at, result, executed_at, version, tenant_id
                ) values (
                    :id, :tool, :upstream, :upstreamTool, cast(:arguments as jsonb),
                    :agentId, :onBehalfOf, :sessionId, :correlationId,
                    :policyVersion, :ruleId, :status,
                    :createdAt, :expiresAt, :decidedAt, :decidedBy, :decisionReason,
                    :execution, :executionStartedAt, cast(:result as jsonb), :executedAt, :version, :tenantId
                )
                """)
                .param("id", approval.id())
                .param("tool", approval.tool())
                .param("upstream", approval.upstream())
                .param("upstreamTool", approval.upstreamTool())
                .param("arguments", argumentsJson, Types.VARCHAR)
                .param("agentId", approval.agentId())
                .param("onBehalfOf", approval.onBehalfOf(), Types.VARCHAR)
                .param("sessionId", approval.sessionId())
                .param("correlationId", approval.correlationId())
                .param("policyVersion", approval.policyVersion())
                .param("ruleId", approval.ruleId(), Types.VARCHAR)
                .param("status", approval.status().name())
                .param("createdAt", toOffsetDateTime(approval.createdAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("expiresAt", toOffsetDateTime(approval.expiresAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("decidedAt", toOffsetDateTime(approval.decidedAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("decidedBy", approval.decidedBy(), Types.VARCHAR)
                .param("decisionReason", approval.decisionReason(), Types.VARCHAR)
                .param("execution", approval.execution().name())
                .param("executionStartedAt", toOffsetDateTime(executionStartedAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("result", resultJson, Types.VARCHAR)
                .param("executedAt", toOffsetDateTime(approval.executedAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("version", approval.version())
                .param("tenantId", approval.tenantId(), Types.VARCHAR)
                .update();
    }

    /** Returns a single approval record by ID. */
    public Optional<Approval> findById(UUID id) {
        return jdbc.sql("select " + SELECT_COLUMNS + " from approvals where id = :id")
                .param("id", id)
                .query(this::mapRow)
                .optional();
    }

    /** Returns a single approval record by ID scoped to {@code tenantId}. */
    public Optional<Approval> findByIdAndTenant(UUID id, String tenantId) {
        return jdbc.sql("select " + SELECT_COLUMNS + " from approvals where id = :id and tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    /** Lists records with the given status, newest first, up to the limit. */
    public List<Approval> findByStatus(ApprovalStatus status, int limit) {
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from approvals where status = :status order by created_at desc limit :limit")
                .param("status", status.name())
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    /** Lists records for a tenant with the given status, newest first, up to the limit. */
    public List<Approval> findByTenantAndStatus(String tenantId, ApprovalStatus status, int limit) {
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from approvals where tenant_id = :tenantId and status = :status"
                        + " order by created_at desc limit :limit")
                .param("tenantId", tenantId)
                .param("status", status.name())
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    /** Lists all records, newest first, up to the limit. */
    public List<Approval> findAll(int limit) {
        return jdbc.sql("select " + SELECT_COLUMNS + " from approvals order by created_at desc limit :limit")
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    /** Lists all records for a tenant, newest first, up to the limit. */
    public List<Approval> findByTenant(String tenantId, int limit) {
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from approvals where tenant_id = :tenantId order by created_at desc limit :limit")
                .param("tenantId", tenantId)
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    /**
     * Conditional {@code PENDING -> APPROVED | REJECTED} transition.
     *
     * @return number of affected rows (1 if succeeded, 0 if transition rejected)
     */
    public int decide(
            UUID id,
            int expectedVersion,
            ApprovalStatus targetStatus,
            String decidedBy,
            String reason,
            Instant now) {
        if (targetStatus != ApprovalStatus.APPROVED && targetStatus != ApprovalStatus.REJECTED) {
            throw new IllegalArgumentException("Can only transition to APPROVED or REJECTED: " + targetStatus);
        }
        return jdbc.sql("""
                update approvals
                   set status = :targetStatus,
                       decided_at = :now,
                       decided_by = :decidedBy,
                       decision_reason = :reason,
                       version = version + 1
                 where id = :id
                   and status = 'PENDING'
                   and version = :expectedVersion
                   and expires_at > :now
                """)
                .param("targetStatus", targetStatus.name())
                .param("now", toOffsetDateTime(now), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("decidedBy", decidedBy, Types.VARCHAR)
                .param("reason", reason, Types.VARCHAR)
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    /**
     * Marks all past-due {@code PENDING} records as {@code EXPIRED} in bulk.
     *
     * @return number of expired records
     */
    public int expireDue(Instant now) {
        return expireDueReturning(now).size();
    }

    /**
     * Transitions all past-due {@code PENDING} records to {@code EXPIRED} and returns the expired records.
     */
    public List<Approval> expireDueReturning(Instant now) {
        return jdbc.sql("""
                update approvals
                   set status = 'EXPIRED',
                       version = version + 1
                 where status = 'PENDING'
                   and expires_at <= :now
                """ + "returning " + SELECT_COLUMNS)
                .param("now", toOffsetDateTime(now), Types.TIMESTAMP_WITH_TIMEZONE)
                .query(this::mapRow)
                .list();
    }

    /**
     * Atomically transitions an approved, not-yet-executed record to {@code RUNNING} and records
     * {@code execution_started_at}.
     *
     * @return 1 if this call won execution rights; 0 if another call claimed it or it is not eligible
     */
    public int claimForExecution(UUID id, Instant now) {
        return jdbc.sql("""
                update approvals
                   set execution = 'RUNNING',
                       execution_started_at = :now,
                       version = version + 1
                 where id = :id
                   and status = 'APPROVED'
                   and execution = 'NOT_STARTED'
                   and expires_at > :now
                """)
                .param("id", id)
                .param("now", toOffsetDateTime(now), Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
    }

    /**
     * Finds records currently in {@code RUNNING} whose execution started at or before
     * {@code startedBefore}. Falls back to {@code decided_at} / {@code created_at} if
     * {@code execution_started_at} is null (e.g., rows migrated from older schemas).
     */
    public List<Approval> findStuckRunning(Instant startedBefore) {
        Objects.requireNonNull(startedBefore, "startedBefore");
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from approvals"
                        + " where execution = 'RUNNING'"
                        + "   and coalesce(execution_started_at, decided_at, created_at) <= :startedBefore"
                        + " order by coalesce(execution_started_at, decided_at, created_at) asc")
                .param("startedBefore", toOffsetDateTime(startedBefore), Types.TIMESTAMP_WITH_TIMEZONE)
                .query(this::mapRow)
                .list();
    }

    /**
     * Transitions a single {@code RUNNING} record to {@code UNKNOWN} using optimistic locking.
     *
     * @return 1 if this call transitioned the record; 0 if its state or version changed concurrently
     */
    public int markExecutionUnknown(UUID id, int expectedVersion) {
        Objects.requireNonNull(id, "id");
        return jdbc.sql("""
                update approvals
                   set execution = 'UNKNOWN',
                       version = version + 1
                 where id = :id
                   and execution = 'RUNNING'
                   and version = :expectedVersion
                """)
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    /** Stores the execution result of a {@code RUNNING} record and marks it {@code DONE}. */
    public int completeExecution(UUID id, McpSchema.CallToolResult result, Instant executedAt) {
        Objects.requireNonNull(result, "result");
        String resultJson = jsonMapper.writeValueAsString(result);
        return jdbc.sql("""
                update approvals
                   set execution = 'DONE',
                       result = cast(:result as jsonb),
                       executed_at = :executedAt,
                       version = version + 1
                 where id = :id
                   and execution = 'RUNNING'
                """)
                .param("result", resultJson, Types.VARCHAR)
                .param("executedAt", toOffsetDateTime(executedAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("id", id)
                .update();
    }

    private Approval mapRow(ResultSet rs, int rowNum) throws SQLException {
        String argsJson = rs.getString("arguments");
        Map<String, Object> arguments = argsJson == null
                ? Map.of()
                : jsonMapper.readValue(argsJson, MAP_TYPE);

        String resultJson = rs.getString("result");
        McpSchema.CallToolResult result = resultJson == null
                ? null
                : jsonMapper.readValue(resultJson, McpSchema.CallToolResult.class);

        return new Approval(
                rs.getObject("id", UUID.class),
                rs.getString("tool"),
                rs.getString("upstream"),
                rs.getString("upstream_tool"),
                arguments,
                rs.getString("agent_id"),
                rs.getString("on_behalf_of"),
                rs.getString("session_id"),
                rs.getString("correlation_id"),
                rs.getString("policy_version"),
                rs.getString("rule_id"),
                ApprovalStatus.valueOf(rs.getString("status")),
                toInstant(rs, "created_at"),
                toInstant(rs, "expires_at"),
                toInstant(rs, "decided_at"),
                rs.getString("decided_by"),
                rs.getString("decision_reason"),
                ExecutionState.valueOf(rs.getString("execution")),
                result,
                toInstant(rs, "executed_at"),
                rs.getInt("version"),
                rs.getString("tenant_id"));
    }

    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant toInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
