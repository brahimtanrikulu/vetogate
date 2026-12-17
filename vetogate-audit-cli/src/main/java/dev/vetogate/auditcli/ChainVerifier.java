package dev.vetogate.auditcli;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Streams an {@link AuditSource} once to verify the full {@code VGA1} hash chain and
 * cross-check any supplied checkpoints in constant memory (plus O(checkpoints)).
 */
public final class ChainVerifier {

    public static final String REASON_SEQ_GAP = "seq_gap";

    public static final String REASON_PREV_HASH_MISMATCH = "prev_hash_mismatch";

    public static final String REASON_HASH_MISMATCH = "hash_mismatch";

    public VerificationOutcome verify(
            AuditSource source,
            List<CheckpointFile.Checkpoint> checkpoints,
            String checkpointSecret) throws Exception {
        Objects.requireNonNull(source, "source");
        List<CheckpointFile.Checkpoint> safeCheckpoints = checkpoints == null ? List.of() : checkpoints;

        Set<Long> watchedSeqs = new HashSet<>();
        for (CheckpointFile.Checkpoint cp : safeCheckpoints) {
            watchedSeqs.add(cp.seq());
        }
        Map<Long, String> observedHashes = new HashMap<>();

        long[] expectedSeq = { 1L };
        long[] count = { 0L };
        long[] lastSeq = { 0L };
        String[] expectedPrevHash = { ChainHash.GENESIS_PREV_HASH };
        String[] headHash = { null };
        VerificationOutcome.Broken[] firstBreak = { null };

        source.stream(row -> {
            if (row.seq() != expectedSeq[0]) {
                firstBreak[0] = new VerificationOutcome.Broken(
                        expectedSeq[0],
                        REASON_SEQ_GAP,
                        Long.toString(expectedSeq[0]),
                        Long.toString(row.seq()));
                throw new AuditSource.StopStreamingException();
            }
            if (!expectedPrevHash[0].equals(row.prevHash())) {
                firstBreak[0] = new VerificationOutcome.Broken(
                        row.seq(),
                        REASON_PREV_HASH_MISMATCH,
                        expectedPrevHash[0],
                        row.prevHash());
                throw new AuditSource.StopStreamingException();
            }
            String recomputed = ChainHash.computeHash(row);
            if (!recomputed.equals(row.hash())) {
                firstBreak[0] = new VerificationOutcome.Broken(
                        row.seq(),
                        REASON_HASH_MISMATCH,
                        recomputed,
                        row.hash());
                throw new AuditSource.StopStreamingException();
            }
            if (watchedSeqs.contains(row.seq())) {
                observedHashes.put(row.seq(), row.hash());
            }
            count[0]++;
            lastSeq[0] = row.seq();
            headHash[0] = row.hash();
            expectedPrevHash[0] = row.hash();
            expectedSeq[0]++;
        });

        if (firstBreak[0] != null) {
            return firstBreak[0];
        }

        for (CheckpointFile.Checkpoint cp : safeCheckpoints) {
            if (checkpointSecret != null) {
                if (!ChainHash.verifyCheckpointSignature(
                        checkpointSecret, cp.seq(), cp.hash(), cp.createdAtRaw(), cp.signature())) {
                    return new VerificationOutcome.CheckpointMismatch(
                            "Invalid checkpoint signature at line " + cp.lineNumber() + " (seq " + cp.seq() + ")");
                }
            }
            String actualHash = observedHashes.get(cp.seq());
            if (actualHash == null) {
                return new VerificationOutcome.CheckpointMismatch(
                        "Checkpoint seq " + cp.seq() + " not found in chain (last seq " + lastSeq[0] + ")");
            }
            if (!actualHash.equals(cp.hash())) {
                return new VerificationOutcome.CheckpointMismatch(
                        "Checkpoint hash mismatch at seq " + cp.seq()
                                + ": expected " + cp.hash() + ", actual " + actualHash);
            }
        }

        return new VerificationOutcome.Valid(count[0], lastSeq[0], headHash[0]);
    }

    /** Result of verifying an audit chain and optional checkpoints. */
    public sealed interface VerificationOutcome {

        record Valid(long count, long lastSeq, String headHash) implements VerificationOutcome {

            public Valid {
                if (count < 0) {
                    throw new IllegalArgumentException("count must not be negative");
                }
            }
        }

        record Broken(long seq, String reason, String expected, String actual) implements VerificationOutcome {

            public Broken {
                Objects.requireNonNull(reason, "reason");
            }
        }

        record CheckpointMismatch(String message) implements VerificationOutcome {

            public CheckpointMismatch {
                Objects.requireNonNull(message, "message");
            }
        }
    }
}
