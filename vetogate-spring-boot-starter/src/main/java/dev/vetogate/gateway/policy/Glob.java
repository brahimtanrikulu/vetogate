package dev.vetogate.gateway.policy;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Simple glob matcher: {@code *} matches any character sequence (including dots), {@code ?} matches
 * a single character; all other characters match literally. Full-string, case-sensitive match.
 */
public final class Glob {

    private final String raw;

    private final Pattern pattern;

    private Glob(String raw, Pattern pattern) {
        this.raw = raw;
        this.pattern = pattern;
    }

    public static Glob compile(String raw) {
        Objects.requireNonNull(raw, "raw");
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '*') {
                regex.append(".*");
            }
            else if (c == '?') {
                regex.append('.');
            }
            else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return new Glob(raw, Pattern.compile(regex.toString(), Pattern.DOTALL));
    }

    public boolean matches(String value) {
        return value != null && pattern.matcher(value).matches();
    }

    /** Whether the pattern is exactly {@code "*"} (used for matching {@code onBehalfOf == null}). */
    public boolean isWildcardAll() {
        return "*".equals(raw);
    }

    public String raw() {
        return raw;
    }
}
