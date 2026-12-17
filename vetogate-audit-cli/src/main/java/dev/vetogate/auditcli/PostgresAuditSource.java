package dev.vetogate.auditcli;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Streams {@code audit_events} directly from PostgreSQL using a server-side cursor
 * ({@code autoCommit = false}, {@code fetchSize = 1000}) for constant-memory verification.
 */
public final class PostgresAuditSource implements AuditSource {

    private static final int FETCH_SIZE = 1000;

    private static final String QUERY = """
            select seq, id, occurred_at, event_type,
                   agent_id, on_behalf_of, session_id, correlation_id,
                   tool, args_hash, decision, risk, rule_id, policy_version,
                   approval_id, actor, details, prev_hash, hash
              from audit_events
             order by seq asc
            """;

    private final String jdbcUrl;

    private final String user;

    private final String password;

    public PostgresAuditSource(String jdbcUrl, String user, String password) {
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        this.user = Objects.requireNonNull(user, "user");
        this.password = Objects.requireNonNull(password, "password");
    }

    @Override
    public void stream(Consumer<AuditRow> consumer) throws SQLException {
        Objects.requireNonNull(consumer, "consumer");
        try (Connection connection = DriverManager.getConnection(jdbcUrl, user, password)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(
                    QUERY, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                ps.setFetchSize(FETCH_SIZE);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        consumer.accept(mapRow(rs));
                    }
                }
            }
            catch (StopStreamingException ignored) {
                // Early termination requested by verifier after finding a break.
            }
            finally {
                connection.rollback();
            }
        }
    }

    private static AuditRow mapRow(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        UUID approvalId = rs.getObject("approval_id", UUID.class);
        OffsetDateTime occurredAt = rs.getObject("occurred_at", OffsetDateTime.class);
        Instant instant = occurredAt == null ? null : occurredAt.toInstant().truncatedTo(ChronoUnit.MICROS);
        return new AuditRow(
                rs.getLong("seq"),
                id == null ? null : id.toString().toLowerCase(Locale.ROOT),
                instant,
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
                approvalId == null ? null : approvalId.toString().toLowerCase(Locale.ROOT),
                rs.getString("actor"),
                rs.getString("details"),
                rs.getString("prev_hash"),
                rs.getString("hash"));
    }
}
