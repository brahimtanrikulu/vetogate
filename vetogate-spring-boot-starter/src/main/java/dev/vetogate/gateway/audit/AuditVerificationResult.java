package dev.vetogate.gateway.audit;

import java.time.Instant;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Result of verifying the audit hash chain ({@code GET /api/audit/verify}).
 *
 * @param valid      {@code true} if the entire chain is intact
 * @param checked    number of records verified
 * @param lastSeq    sequence number of the last valid record, or {@code null} if none
 * @param headHash   hash of the last valid record, or {@code null} if none
 * @param brokenAt   details of the first detected break, or {@code null} when valid
 * @param verifiedAt timestamp when verification completed
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditVerificationResult(
        boolean valid,
        long checked,
        Long lastSeq,
        String headHash,
        ChainBreak brokenAt,
        Instant verifiedAt) {

    public AuditVerificationResult {
        Objects.requireNonNull(verifiedAt, "verifiedAt");
    }

    /** First break discovered while scanning the chain. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ChainBreak(long seq, String reason, String expected, String actual) {

        public static final String REASON_SEQ_GAP = "seq_gap";

        public static final String REASON_PREV_HASH_MISMATCH = "prev_hash_mismatch";

        public static final String REASON_HASH_MISMATCH = "hash_mismatch";

        public ChainBreak {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
