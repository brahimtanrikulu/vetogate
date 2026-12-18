package dev.vetogate.gateway.pii;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Result of masking a plain text string.
 *
 * @param text   masked text (or the original string if nothing matched)
 * @param counts number of masked occurrences per detector type
 */
public record MaskedText(String text, Map<String, Integer> counts) {

    public MaskedText {
        counts = (counts == null || counts.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(counts));
    }

    /** Returns {@code true} if at least one PII span was masked. */
    public boolean masked() {
        return !counts.isEmpty();
    }
}
