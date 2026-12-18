package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.UUID;

/**
 * Validated search parameters for {@code GET /api/audit/events}.
 *
 * @param type          optional exact match on {@code event_type}
 * @param agent         optional exact match on {@code agent_id}
 * @param tool          optional exact match on {@code tool}
 * @param approvalId    optional exact match on {@code approval_id}
 * @param correlationId optional exact match on {@code correlation_id}
 * @param from          optional inclusive lower bound on {@code occurred_at}
 * @param to            optional inclusive upper bound on {@code occurred_at}
 * @param beforeSeq     optional exclusive upper bound on {@code seq} for cursor paging
 * @param limit         page size between {@value #MIN_LIMIT} and {@value #MAX_LIMIT}
 * @param tenant        optional exact match on {@code details.tenant} for multi-tenant isolation
 */
public record AuditQuery(
        String type,
        String agent,
        String tool,
        UUID approvalId,
        String correlationId,
        Instant from,
        Instant to,
        Long beforeSeq,
        int limit,
        String tenant) {

    public static final int DEFAULT_LIMIT = 50;

    public static final int MIN_LIMIT = 1;

    public static final int MAX_LIMIT = 200;

    public AuditQuery {
        if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be between " + MIN_LIMIT + " and " + MAX_LIMIT);
        }
    }

    /** Convenience constructor for single-tenant queries ({@code tenant = null}). */
    public AuditQuery(
            String type,
            String agent,
            String tool,
            UUID approvalId,
            String correlationId,
            Instant from,
            Instant to,
            Long beforeSeq,
            int limit) {
        this(type, agent, tool, approvalId, correlationId, from, to, beforeSeq, limit, null);
    }
}
