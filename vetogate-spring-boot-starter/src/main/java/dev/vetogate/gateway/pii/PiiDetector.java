package dev.vetogate.gateway.pii;

import java.util.List;
import java.util.Objects;

/**
 * Detector for a single category of personally identifiable information (PII).
 */
public sealed interface PiiDetector permits BuiltInPiiDetector, CustomPiiDetector {

    /** Stable detector name used in configuration, audit counts, and {@code [REDACTED:<name>]} tokens. */
    String type();

    /** Finds validated non-empty matches in {@code text}. */
    List<Match> findMatches(String text);

    /** Formats a matched span according to {@code mode}. */
    String mask(String matched, PiiMaskMode mode);

    /** A validated match span {@code [start, end)} in the input text. */
    record Match(int start, int end, String matched) {

        public Match {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("Invalid match span: [" + start + ", " + end + ")");
            }
            Objects.requireNonNull(matched, "matched");
        }
    }
}
