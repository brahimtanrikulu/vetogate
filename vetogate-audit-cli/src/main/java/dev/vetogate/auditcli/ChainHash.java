package dev.vetogate.auditcli;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Independent implementation of the Vetogate {@code VGA1} audit hash-chain format and
 * checkpoint HMAC-SHA256 verification.
 * <p>
 * This class intentionally does NOT depend on {@code vetogate-gateway}: re-implementing the
 * hashing specification independently ensures that any defect in the gateway's writer cannot
 * mask itself during offline verification.
 */
public final class ChainHash {

    /** Expected {@code prev_hash} of the first record ({@code seq = 1}): 64 zero characters. */
    public static final String GENESIS_PREV_HASH = "0".repeat(64);

    private static final byte[] HEADER = "VGA1\n".getBytes(StandardCharsets.UTF_8);

    private static final byte[] NULL_FIELD_SUFFIX = "=-1:\n".getBytes(StandardCharsets.UTF_8);

    private static final DateTimeFormatter HASH_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private ChainHash() {
    }

    /** Formats an {@link Instant} truncated to microseconds in UTC with exactly 6 fraction digits. */
    public static String formatTimestamp(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return HASH_TIMESTAMP_FORMAT.format(instant.truncatedTo(ChronoUnit.MICROS));
    }

    /** Computes the expected lowercase SHA-256 hex hash of the given audit row in {@code VGA1} format. */
    public static String computeHash(AuditRow row) {
        Objects.requireNonNull(row, "row");
        MessageDigest digest = sha256();
        digest.update(HEADER);
        updateField(digest, "seq", Long.toString(row.seq()));
        updateField(digest, "id", normalizeUuid(row.id()));
        updateField(digest, "occurred_at", formatTimestamp(row.occurredAt()));
        updateField(digest, "event_type", row.eventType());
        updateField(digest, "agent_id", row.agentId());
        updateField(digest, "on_behalf_of", row.onBehalfOf());
        updateField(digest, "session_id", row.sessionId());
        updateField(digest, "correlation_id", row.correlationId());
        updateField(digest, "tool", row.tool());
        updateField(digest, "args_hash", row.argsHash());
        updateField(digest, "decision", row.decision());
        updateField(digest, "risk", row.risk());
        updateField(digest, "rule_id", row.ruleId());
        updateField(digest, "policy_version", row.policyVersion());
        updateField(digest, "approval_id", normalizeUuid(row.approvalId()));
        updateField(digest, "actor", row.actor());
        updateField(digest, "details", row.detailsRaw());
        updateField(digest, "prev_hash", row.prevHash());
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Computes the lowercase HMAC-SHA256 hex signature of a checkpoint line. */
    public static String computeCheckpointSignature(String secret, long seq, String hash, String createdAtRaw) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(hash, "hash");
        Objects.requireNonNull(createdAtRaw, "createdAtRaw");
        String payload = seq + "\n" + hash + "\n" + createdAtRaw;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", e);
        }
    }

    /** Constant-time verification of a checkpoint HMAC-SHA256 hex signature. */
    public static boolean verifyCheckpointSignature(
            String secret,
            long seq,
            String hash,
            String createdAtRaw,
            String actualSignature) {
        if (actualSignature == null || actualSignature.isBlank()) {
            return false;
        }
        String expected = computeCheckpointSignature(secret, seq, hash, createdAtRaw);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actualSignature.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    private static String normalizeUuid(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static void updateField(MessageDigest digest, String name, String value) {
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        if (value == null) {
            digest.update(NULL_FIELD_SUFFIX);
            return;
        }
        byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(("=" + valueBytes.length + ":").getBytes(StandardCharsets.UTF_8));
        digest.update(valueBytes);
        digest.update((byte) '\n');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
