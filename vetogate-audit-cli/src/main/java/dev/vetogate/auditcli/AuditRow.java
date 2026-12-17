package dev.vetogate.auditcli;

import java.time.Instant;
import java.util.Objects;

/**
 * Single audit record read from PostgreSQL or an exported NDJSON file.
 */
public record AuditRow(
        long seq,
        String id,
        Instant occurredAt,
        String eventType,
        String agentId,
        String onBehalfOf,
        String sessionId,
        String correlationId,
        String tool,
        String argsHash,
        String decision,
        String risk,
        String ruleId,
        String policyVersion,
        String approvalId,
        String actor,
        String detailsRaw,
        String prevHash,
        String hash) {

    public AuditRow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(detailsRaw, "detailsRaw");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
    }
}
