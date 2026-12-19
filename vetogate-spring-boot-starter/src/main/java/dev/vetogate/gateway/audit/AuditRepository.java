package dev.vetogate.gateway.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL repository for the append-only {@code audit_events} table ({@link JdbcClient}).
 */
@Repository
@DependsOn("vetogateSchemaMigrator")
public class AuditRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final String SELECT_COLUMNS = """
            seq, id, occurred_at, event_type,
            agent_id, on_behalf_of, session_id, correlation_id,
            tool, args_hash, decision, risk, rule_id, policy_version,
            approval_id, actor, details, prev_hash, hash
            """;

    private final JdbcClient jdbc;

    private final JsonMapper jsonMapper;

    public AuditRepository(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    /** Acquires the transaction-scoped PostgreSQL advisory lock that serializes audit chain appends. */
    public void acquireChainLock(long lockKey) {
        jdbc.sql("select pg_advisory_xact_lock(:lockKey)")
                .param("lockKey", lockKey)
                .query((rs, rowNum) -> Boolean.TRUE)
                .single();
    }

    /** Returns the current head of the chain, or empty when {@code audit_events} has no rows. */
    public Optional<ChainHead> findHead() {
        return jdbc.sql("select seq, hash, occurred_at from audit_events order by seq desc limit 1")
                .query((rs, rowNum) -> new ChainHead(
                        rs.getLong("seq"),
                        rs.getString("hash"),
                        toInstant(rs, "occurred_at")))
                .optional();
    }

    /** Inserts a fully hashed audit record into {@code audit_events}. */
    public void insert(AuditRecord record) {
        Objects.requireNonNull(record, "record");
        jdbc.sql("""
                insert into audit_events (
                    seq, id, occurred_at, event_type,
                    agent_id, on_behalf_of, session_id, correlation_id,
                    tool, args_hash, decision, risk, rule_id, policy_version,
                    approval_id, actor, details, prev_hash, hash
                ) values (
                    :seq, :id, :occurredAt, :eventType,
                    :agentId, :onBehalfOf, :sessionId, :correlationId,
                    :tool, :argsHash, :decision, :risk, :ruleId, :policyVersion,
                    :approvalId, :actor, :details, :prevHash, :hash
                )
                """)
                .param("seq", record.seq())
                .param("id", record.id())
                .param("occurredAt", toOffsetDateTime(record.occurredAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("eventType", record.eventType())
                .param("agentId", record.agentId(), Types.VARCHAR)
                .param("onBehalfOf", record.onBehalfOf(), Types.VARCHAR)
                .param("sessionId", record.sessionId(), Types.VARCHAR)
                .param("correlationId", record.correlationId(), Types.VARCHAR)
                .param("tool", record.tool(), Types.VARCHAR)
                .param("argsHash", record.argsHash(), Types.VARCHAR)
                .param("decision", record.decision(), Types.VARCHAR)
                .param("risk", record.risk(), Types.VARCHAR)
                .param("ruleId", record.ruleId(), Types.VARCHAR)
                .param("policyVersion", record.policyVersion(), Types.VARCHAR)
                .param("approvalId", record.approvalId(), Types.OTHER)
                .param("actor", record.actor(), Types.VARCHAR)
                .param("details", record.detailsRaw(), Types.VARCHAR)
                .param("prevHash", record.prevHash())
                .param("hash", record.hash())
                .update();
    }

    /**
     * Reads up to {@code limit} records strictly after {@code afterSeq} (or from the very start
     * when {@code afterSeq == null}), ordered by {@code seq ASC}.
     */
    public List<AuditRecord> findBatchAfter(Long afterSeq, int limit) {
        if (afterSeq == null) {
            return jdbc.sql("select " + SELECT_COLUMNS + " from audit_events order by seq asc limit :limit")
                    .param("limit", limit)
                    .query(this::mapRecord)
                    .list();
        }
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from audit_events where seq > :afterSeq order by seq asc limit :limit")
                .param("afterSeq", afterSeq)
                .param("limit", limit)
                .query(this::mapRecord)
                .list();
    }

    /** Reads up to {@code limit} records starting at {@code fromSeq} inclusive, ordered by {@code seq ASC}. */
    public List<AuditRecord> findBatchFrom(long fromSeq, int limit) {
        return jdbc.sql("select " + SELECT_COLUMNS
                        + " from audit_events where seq >= :fromSeq order by seq asc limit :limit")
                .param("fromSeq", fromSeq)
                .param("limit", limit)
                .query(this::mapRecord)
                .list();
    }

    /** Searches audit events newest first with cursor pagination. */
    public AuditEventsPage search(AuditQuery query) {
        Objects.requireNonNull(query, "query");
        StringBuilder sql = new StringBuilder("select ").append(SELECT_COLUMNS)
                .append(" from audit_events where 1 = 1");
        Map<String, Object> params = new LinkedHashMap<>();

        if (query.type() != null) {
            sql.append(" and event_type = :type");
            params.put("type", query.type());
        }
        if (query.agent() != null) {
            sql.append(" and agent_id = :agent");
            params.put("agent", query.agent());
        }
        if (query.tool() != null) {
            sql.append(" and tool = :tool");
            params.put("tool", query.tool());
        }
        if (query.approvalId() != null) {
            sql.append(" and approval_id = :approvalId");
            params.put("approvalId", query.approvalId());
        }
        if (query.correlationId() != null) {
            sql.append(" and correlation_id = :correlationId");
            params.put("correlationId", query.correlationId());
        }
        if (query.from() != null) {
            sql.append(" and occurred_at >= :from");
            params.put("from", toOffsetDateTime(query.from()));
        }
        if (query.to() != null) {
            sql.append(" and occurred_at <= :to");
            params.put("to", toOffsetDateTime(query.to()));
        }
        if (query.beforeSeq() != null) {
            sql.append(" and seq < :beforeSeq");
            params.put("beforeSeq", query.beforeSeq());
        }
        if (query.tenant() != null) {
            sql.append(" and (cast(details as jsonb) ->> 'tenant') = :tenant");
            params.put("tenant", query.tenant());
        }
        sql.append(" order by seq desc limit :limitPlusOne");
        params.put("limitPlusOne", query.limit() + 1);

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if (entry.getValue() instanceof OffsetDateTime odt) {
                spec = spec.param(entry.getKey(), odt, Types.TIMESTAMP_WITH_TIMEZONE);
            }
            else {
                spec = spec.param(entry.getKey(), entry.getValue());
            }
        }

        List<AuditRecord> fetched = spec.query(this::mapRecord).list();
        boolean hasMore = fetched.size() > query.limit();
        List<AuditRecord> pageRecords = hasMore ? fetched.subList(0, query.limit()) : fetched;
        List<AuditEvent> events = pageRecords.stream().map(this::toEvent).toList();
        Long nextBeforeSeq = hasMore ? pageRecords.getLast().seq() : null;
        return new AuditEventsPage(events, nextBeforeSeq);
    }

    /**
     * Returns the newest events of the given types recorded in one gateway session at or before
     * {@code before}, newest first.
     *
     * @param sessionId gateway session ID
     * @param tenant    tenant to restrict to, or {@code null} for single-tenant deployments
     * @param before    inclusive upper bound on {@code occurred_at}
     * @param types     event types to include
     * @param limit     maximum number of events
     */
    public List<AuditEvent> findSessionActivity(
            String sessionId, String tenant, Instant before, Set<String> types, int limit) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(before, "before");
        if (types == null || types.isEmpty() || limit <= 0) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("select ").append(SELECT_COLUMNS).append("""
                 from audit_events
                where session_id = :sessionId
                  and event_type in (:types)
                  and occurred_at <= :before
                """);
        if (tenant != null) {
            sql.append(" and (cast(details as jsonb) ->> 'tenant') = :tenant");
        }
        sql.append(" order by seq desc limit :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString())
                .param("sessionId", sessionId)
                .param("types", List.copyOf(types))
                .param("before", toOffsetDateTime(before), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("limit", limit);
        if (tenant != null) {
            spec = spec.param("tenant", tenant);
        }
        return spec.query(this::mapRecord).list().stream().map(this::toEvent).toList();
    }

    private AuditEvent toEvent(AuditRecord record) {
        Map<String, Object> details = record.detailsRaw().isBlank()
                ? Map.of()
                : jsonMapper.readValue(record.detailsRaw(), MAP_TYPE);
        return new AuditEvent(
                record.seq(),
                record.id(),
                record.occurredAt(),
                record.eventType(),
                record.agentId(),
                record.onBehalfOf(),
                record.sessionId(),
                record.correlationId(),
                record.tool(),
                record.argsHash(),
                record.decision(),
                record.risk(),
                record.ruleId(),
                record.policyVersion(),
                record.approvalId(),
                record.actor(),
                details,
                record.prevHash(),
                record.hash());
    }

    private AuditRecord mapRecord(ResultSet rs, int rowNum) throws SQLException {
        return new AuditRecord(
                rs.getLong("seq"),
                rs.getObject("id", UUID.class),
                toInstant(rs, "occurred_at"),
                rs.getString("event_type"),
                rs.getString("agent_id"),
                rs.getString("on_behalf_of"),
                rs.getString("session_id"),
                rs.getString("correlation_id"),
                rs.getString("tool"),
                rs.getString("args_hash"),
                rs.getString("decision"),
                rs.getString("risk"),
                rs.getString("rule_id"),
                rs.getString("policy_version"),
                rs.getObject("approval_id", UUID.class),
                rs.getString("actor"),
                rs.getString("details"),
                rs.getString("prev_hash"),
                rs.getString("hash"));
    }

    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant toInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** Head pointer of the audit chain. */
    public record ChainHead(long seq, String hash, Instant occurredAt) {
    }
}
