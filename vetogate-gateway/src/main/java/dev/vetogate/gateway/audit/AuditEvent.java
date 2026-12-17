package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Audit event representation returned by {@code GET /api/audit/events}.
 * Null fields are always serialized as explicit JSON {@code null}.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditEvent(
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
        Map<String, Object> details,
        String prevHash,
        String hash) {

    public AuditEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
        details = details == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }
}
