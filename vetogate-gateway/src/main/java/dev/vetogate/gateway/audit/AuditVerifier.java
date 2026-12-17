package dev.vetogate.gateway.audit;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import dev.vetogate.gateway.audit.AuditVerificationResult.ChainBreak;

import org.springframework.stereotype.Service;

/**
 * Verifies the entire {@code audit_events} hash chain in constant-memory batches.
 * <p>
 * Scans rows in {@code seq ASC} order in batches of {@value #BATCH_SIZE}, verifying gapless
 * sequence numbers starting from 1, {@code prev_hash} linkage, and recomputed {@code VGA1}
 * SHA-256 digests. Stops at the first detected break.
 */
@Service
public class AuditVerifier {

    static final int BATCH_SIZE = 1000;

    private final AuditRepository repository;

    private final Clock clock;

    public AuditVerifier(AuditRepository repository, Optional<Clock> clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.clock = clock.orElse(Clock.systemUTC());
    }

    /** Verifies all records currently in {@code audit_events} and reports the result. */
    public AuditVerificationResult verify() {
        long expectedSeq = 1L;
        String expectedPrevHash = AuditHash.GENESIS_PREV_HASH;
        long checked = 0L;
        Long lastValidSeq = null;
        String headHash = null;
        Long afterSeq = null;

        while (true) {
            List<AuditRecord> batch = repository.findBatchAfter(afterSeq, BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            for (AuditRecord record : batch) {
                checked++;
                if (record.seq() != expectedSeq) {
                    return broken(checked, lastValidSeq, headHash, new ChainBreak(
                            expectedSeq,
                            ChainBreak.REASON_SEQ_GAP,
                            Long.toString(expectedSeq),
                            Long.toString(record.seq())));
                }
                if (!expectedPrevHash.equals(record.prevHash())) {
                    return broken(checked, lastValidSeq, headHash, new ChainBreak(
                            record.seq(),
                            ChainBreak.REASON_PREV_HASH_MISMATCH,
                            expectedPrevHash,
                            record.prevHash()));
                }
                String recomputed = AuditHash.computeHash(record);
                if (!recomputed.equals(record.hash())) {
                    return broken(checked, lastValidSeq, headHash, new ChainBreak(
                            record.seq(),
                            ChainBreak.REASON_HASH_MISMATCH,
                            recomputed,
                            record.hash()));
                }
                lastValidSeq = record.seq();
                headHash = record.hash();
                expectedPrevHash = record.hash();
                expectedSeq++;
                afterSeq = record.seq();
            }
            if (batch.size() < BATCH_SIZE) {
                break;
            }
        }

        return new AuditVerificationResult(true, checked, lastValidSeq, headHash, null, clock.instant());
    }

    private AuditVerificationResult broken(long checked, Long lastValidSeq, String headHash, ChainBreak chainBreak) {
        Instant verifiedAt = clock.instant();
        return new AuditVerificationResult(false, checked, lastValidSeq, headHash, chainBreak, verifiedAt);
    }
}
