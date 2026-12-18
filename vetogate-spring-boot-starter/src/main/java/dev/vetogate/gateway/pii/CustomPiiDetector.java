package dev.vetogate.gateway.pii;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regex-based custom PII detector configured via {@code vetogate.pii.custom}.
 * Always replaces matches with {@code [REDACTED:<name>]} regardless of {@link PiiMaskMode}.
 */
public final class CustomPiiDetector implements PiiDetector {

    private final String detectorName;

    private final Pattern pattern;

    public CustomPiiDetector(String detectorName, Pattern pattern) {
        this.detectorName = Objects.requireNonNull(detectorName, "detectorName");
        this.pattern = Objects.requireNonNull(pattern, "pattern");
    }

    @Override
    public String type() {
        return detectorName;
    }

    @Override
    public List<Match> findMatches(String text) {
        Objects.requireNonNull(text, "text");
        List<Match> matches = new ArrayList<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            int start = matcher.start();
            int end = matcher.end();
            if (end > start) {
                matches.add(new Match(start, end, matcher.group()));
            }
        }
        return matches;
    }

    @Override
    public String mask(String matched, PiiMaskMode mode) {
        Objects.requireNonNull(matched, "matched");
        Objects.requireNonNull(mode, "mode");
        return "[REDACTED:" + detectorName + "]";
    }
}
