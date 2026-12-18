package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Chain-head checkpoint returned by {@code GET /api/audit/checkpoint} and appended to the checkpoint file.
 *
 * @param seq        sequence number of the chain head
 * @param hash       hash of the chain head
 * @param occurredAt timestamp of the chain head record
 * @param createdAt  timestamp when this checkpoint was created
 * @param signature  lowercase HMAC-SHA256 hex signature, or {@code null} when unsigned
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditCheckpoint(
        long seq,
        String hash,
        Instant occurredAt,
        Instant createdAt,
        String signature) {

    public AuditCheckpoint {
        Objects.requireNonNull(hash, "hash");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
