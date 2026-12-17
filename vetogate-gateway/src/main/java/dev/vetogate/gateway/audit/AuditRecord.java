package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Exact persisted row from the {@code audit_events} table, preserving {@code detailsRaw} verbatim
 * for hash-chain verification and NDJSON export.
 */
public record AuditRecord(
        long seq,
        UUID id,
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
        UUID approvalId,
        String actor,
        String detailsRaw,
        String prevHash,
        String hash) {

    public AuditRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(detailsRaw, "detailsRaw");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
    }

    /** Converts this persisted row into an NDJSON export record with {@code detailsRaw}. */
    public AuditExportEvent toExportEvent() {
        return new AuditExportEvent(
                seq,
                id,
                occurredAt,
                eventType,
                agentId,
                onBehalfOf,
                sessionId,
                correlationId,
                tool,
                argsHash,
                decision,
                risk,
                ruleId,
                policyVersion,
                approvalId,
                actor,
                detailsRaw,
                prevHash,
                hash);
    }
}
