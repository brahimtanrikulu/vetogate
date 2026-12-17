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
 * Kanonik JSON serileştirme ve SHA-256 özet yardımcısı.
 * <p>
 * Schema pinning ({@code ToolPinRegistry}) ve döngü kesici parametre özeti aynı
 * kanonikleştirmeyi kullanır: alan ve harita anahtarları alfabetik sıralanır, {@code null}
 * alanlar atlanır.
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

    /** Verilen nesnenin kanonik JSON baytlarının 64 karakterlik küçük harf SHA-256 özetini döner. */
    public static String sha256Json(Object value) {
        Objects.requireNonNull(value, "value");
        return sha256Hex(CANONICAL_JSON.writeValueAsBytes(value));
    }

    /** Returns the canonical JSON string representation of the given value. */
    public static String canonicalJson(Object value) {
        Objects.requireNonNull(value, "value");
        return CANONICAL_JSON.writeValueAsString(value);
    }

    /** UTF-8 metnin 64 karakterlik küçük harf SHA-256 özetini döner. */
    public static String sha256Hex(String text) {
        Objects.requireNonNull(text, "text");
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** UTF-8 metnin SHA-256 özetinin ilk {@code hexLength} karakterini döner. */
    public static String sha256Prefix(String text, int hexLength) {
        if (hexLength <= 0 || hexLength > 64) {
            throw new IllegalArgumentException("hexLength 1 ile 64 arasında olmalı");
        }
        return sha256Hex(text).substring(0, hexLength);
    }

    /** Bayt dizisinin 64 karakterlik küçük harf SHA-256 özetini döner. */
    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algoritması bulunamadı", e);
        }
    }
}
