package dev.vetogate.gateway.pii;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Result of recursively masking a JSON-like value ({@code Map}, {@code List}, {@code String}, or scalar).
 *
 * @param value  masked value (deep-copied for {@code Map} and {@code List} containers; map keys untouched)
 * @param counts number of masked occurrences per detector type across the structure
 */
public record MaskedJson(Object value, Map<String, Integer> counts) {

    public MaskedJson {
        counts = (counts == null || counts.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(counts));
    }

    /** Returns {@code true} if at least one PII span was masked. */
    public boolean masked() {
        return !counts.isEmpty();
    }
}
