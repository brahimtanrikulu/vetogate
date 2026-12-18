package dev.vetogate.gateway.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical JSON serialization and SHA-256 hashing utility.
 * <p>
 * Schema pinning ({@code ToolPinRegistry}) and loop breaker argument digests share the same
 * canonicalization: fields and map keys are sorted alphabetically and {@code null} fields
 * are omitted.
 */
public final class CanonicalHash {

    private static final JsonMapper CANONICAL_JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .changeDefaultPropertyInclusion(incl -> incl
                    .withValueInclusion(JsonInclude.Include.NON_NULL)
                    .withContentInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private CanonicalHash() {
    }

    /** Returns the 64-character lowercase SHA-256 digest of the object's canonical JSON bytes. */
    public static String sha256Json(Object value) {
        Objects.requireNonNull(value, "value");
        return sha256Hex(CANONICAL_JSON.writeValueAsBytes(value));
    }

    /** Returns the canonical JSON string representation of the given value. */
    public static String canonicalJson(Object value) {
        Objects.requireNonNull(value, "value");
        return CANONICAL_JSON.writeValueAsString(value);
    }

    /** Returns the 64-character lowercase SHA-256 digest of the UTF-8 string. */
    public static String sha256Hex(String text) {
        Objects.requireNonNull(text, "text");
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Returns the first {@code hexLength} characters of the UTF-8 string's SHA-256 digest. */
    public static String sha256Prefix(String text, int hexLength) {
        if (hexLength <= 0 || hexLength > 64) {
            throw new IllegalArgumentException("hexLength must be between 1 and 64");
        }
        return sha256Hex(text).substring(0, hexLength);
    }

    /** Returns the 64-character lowercase SHA-256 digest of the byte array. */
    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
