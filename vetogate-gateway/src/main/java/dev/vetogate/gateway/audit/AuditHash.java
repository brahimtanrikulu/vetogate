package dev.vetogate.gateway.audit;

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
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Deterministic {@code VGA1} hash-chain computation and checkpoint HMAC signing.
 * <p>
 * Format: UTF-8 bytes of {@code "VGA1\n"} followed by each field in fixed order as
 * {@code <name>=<utf8-byte-length>:<value>\n}, or {@code <name>=-1:\n} when {@code null}.
 * Timestamps are truncated to microseconds and formatted in UTC as
 * {@code yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'}.
 */
public final class AuditHash {

    /** Previous hash used for the very first record ({@code seq = 1}): 64 zero characters. */
    public static final String GENESIS_PREV_HASH = "0".repeat(64);

    private static final byte[] FORMAT_HEADER = "VGA1\n".getBytes(StandardCharsets.UTF_8);

    private static final byte[] NULL_SUFFIX = "=-1:\n".getBytes(StandardCharsets.UTF_8);

    private static final DateTimeFormatter HASH_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private AuditHash() {
    }

    /** Formats an {@link Instant} truncated to microseconds in UTC with exactly 6 fractional digits. */
    public static String formatTimestamp(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return HASH_TIMESTAMP_FORMAT.format(instant.truncatedTo(ChronoUnit.MICROS));
    }

    /** Computes the lowercase SHA-256 hex digest of an audit record in {@code VGA1} format. */
    public static String computeHash(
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
            String prevHash) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(detailsRaw, "detailsRaw");
        Objects.requireNonNull(prevHash, "prevHash");

        MessageDigest digest = sha256();
        digest.update(FORMAT_HEADER);
        updateField(digest, "seq", Long.toString(seq));
        updateField(digest, "id", formatUuid(id));
        updateField(digest, "occurred_at", formatTimestamp(occurredAt));
        updateField(digest, "event_type", eventType);
        updateField(digest, "agent_id", agentId);
        updateField(digest, "on_behalf_of", onBehalfOf);
        updateField(digest, "session_id", sessionId);
        updateField(digest, "correlation_id", correlationId);
        updateField(digest, "tool", tool);
        updateField(digest, "args_hash", argsHash);
        updateField(digest, "decision", decision);
        updateField(digest, "risk", risk);
        updateField(digest, "rule_id", ruleId);
        updateField(digest, "policy_version", policyVersion);
        updateField(digest, "approval_id", formatUuid(approvalId));
        updateField(digest, "actor", actor);
        updateField(digest, "details", detailsRaw);
        updateField(digest, "prev_hash", prevHash);
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Computes the lowercase SHA-256 hex digest for an existing {@link AuditRecord}. */
    public static String computeHash(AuditRecord record) {
        Objects.requireNonNull(record, "record");
        return computeHash(
                record.seq(),
                record.id(),
                record.occurredAt(),
                record.eventType(),
                record.agentId(),
                record.onBehalfOf(),
                record.sessionId(),
                record.correlationId(),
                record.tool(),
                record.argsHash(),
                record.decision(),
                record.risk(),
                record.ruleId(),
                record.policyVersion(),
                record.approvalId(),
                record.actor(),
                record.detailsRaw(),
                record.prevHash());
    }

    /** Computes the lowercase HMAC-SHA256 hex signature for a checkpoint line. */
    public static String signCheckpoint(String secret, long seq, String hash, Instant createdAt) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(hash, "hash");
        Objects.requireNonNull(createdAt, "createdAt");
        String payload = seq + "\n" + hash + "\n" + createdAt;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        }
        catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 checkpoint signature", e);
        }
    }

    private static String formatUuid(UUID uuid) {
        return uuid == null ? null : uuid.toString().toLowerCase(Locale.ROOT);
    }

    private static void updateField(MessageDigest digest, String name, String value) {
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        if (value == null) {
            digest.update(NULL_SUFFIX);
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
