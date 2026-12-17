package dev.vetogate.gateway.policy;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Basit glob eşleyici: {@code *} herhangi karakter dizisi (nokta dahil), {@code ?} tek
 * karakter; geri kalan tüm karakterler harfiyen eşlenir. Tam eşleşme, büyük/küçük harf duyarlı.
 */
final class Glob {

    private final String raw;

    private final Pattern pattern;

    private Glob(String raw, Pattern pattern) {
        this.raw = raw;
        this.pattern = pattern;
    }

    static Glob compile(String raw) {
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

    boolean matches(String value) {
        return value != null && pattern.matcher(value).matches();
    }

    /** Yalnız tam {@code "*"} kalıbı mı? ({@code onBehalfOf == null} eşlemesi için.) */
    boolean isWildcardAll() {
        return "*".equals(raw);
    }

    String raw() {
        return raw;
    }
}
