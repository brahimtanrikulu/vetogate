package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Single NDJSON line representation returned by {@code GET /api/audit/export}.
 * Preserves {@code detailsRaw} as the exact stored text so the independent CLI can verify hashes.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditExportEvent(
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

    public AuditExportEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(detailsRaw, "detailsRaw");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
    }
}
