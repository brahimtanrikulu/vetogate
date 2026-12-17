package dev.vetogate.gateway.policy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A single {@code when} condition inside a policy rule.
 * <p>
 * Evaluation yields three outcomes: true ({@link EvalResult#TRUE}), false
 * ({@link EvalResult#FALSE}), or unevaluable ({@link EvalResult#UNEVALUABLE} —
 * missing argument, type mismatch, or malformed URL; causes a fail-closed deny).
 */
sealed interface Condition permits Condition.NumericCompare, Condition.Equality, Condition.Membership,
        Condition.RegexMatch, Condition.UrlHostIn {

    String arg();

    EvalResult evaluateValue(Object raw);

    default EvalResult evaluate(Map<String, Object> arguments) {
        if (arguments == null) {
            return EvalResult.UNEVALUABLE;
        }
        Object raw = arguments.get(arg());
        if (raw == null) {
            return EvalResult.UNEVALUABLE;
        }
        return evaluateValue(raw);
    }

    enum EvalResult {
        TRUE,
        FALSE,
        UNEVALUABLE
    }

    enum Op {
        EQ("eq"),
        NE("ne"),
        GT("gt"),
        GTE("gte"),
        LT("lt"),
        LTE("lte"),
        IN("in"),
        NOT_IN("not_in"),
        MATCHES("matches"),
        URL_HOST_IN("url_host_in");

        private final String yamlName;

        Op(String yamlName) {
            this.yamlName = yamlName;
        }

        String yamlName() {
            return yamlName;
        }

        static Optional<Op> fromYaml(String value) {
            for (Op op : values()) {
                if (op.yamlName.equals(value)) {
                    return Optional.of(op);
                }
            }
            return Optional.empty();
        }
    }

    record NumericCompare(String arg, Op op, BigDecimal threshold) implements Condition {

        @Override
        public EvalResult evaluateValue(Object raw) {
            if (!(raw instanceof Number number)) {
                return EvalResult.UNEVALUABLE;
            }
            BigDecimal actual = toBigDecimal(number);
            if (actual == null) {
                return EvalResult.UNEVALUABLE;
            }
            int cmp = actual.compareTo(threshold);
            boolean matched = switch (op) {
                case GT -> cmp > 0;
                case GTE -> cmp >= 0;
                case LT -> cmp < 0;
                case LTE -> cmp <= 0;
                default -> throw new IllegalStateException("Unexpected numeric operator: " + op);
            };
            return matched ? EvalResult.TRUE : EvalResult.FALSE;
        }
    }

    record Equality(String arg, boolean negate, Object expected) implements Condition {

        @Override
        public EvalResult evaluateValue(Object raw) {
            EvalResult eq = compareEqual(raw, expected);
            if (eq == EvalResult.UNEVALUABLE) {
                return EvalResult.UNEVALUABLE;
            }
            if (!negate) {
                return eq;
            }
            return eq == EvalResult.TRUE ? EvalResult.FALSE : EvalResult.TRUE;
        }
    }

    record Membership(String arg, boolean negate, List<Object> candidates) implements Condition {

        public Membership {
            candidates = List.copyOf(candidates);
        }

        @Override
        public EvalResult evaluateValue(Object raw) {
            if (!isSupportedScalar(raw)) {
                return EvalResult.UNEVALUABLE;
            }
            if (candidates.isEmpty()) {
                return negate ? EvalResult.TRUE : EvalResult.FALSE;
            }
            boolean anyCompatible = false;
            for (Object candidate : candidates) {
                EvalResult eq = compareEqual(raw, candidate);
                if (eq == EvalResult.TRUE) {
                    return negate ? EvalResult.FALSE : EvalResult.TRUE;
                }
                if (eq == EvalResult.FALSE) {
                    anyCompatible = true;
                }
            }
            if (!anyCompatible) {
                return EvalResult.UNEVALUABLE;
            }
            return negate ? EvalResult.TRUE : EvalResult.FALSE;
        }
    }

    record RegexMatch(String arg, Pattern pattern) implements Condition {

        @Override
        public EvalResult evaluateValue(Object raw) {
            if (!(raw instanceof String text)) {
                return EvalResult.UNEVALUABLE;
            }
            return pattern.matcher(text).matches() ? EvalResult.TRUE : EvalResult.FALSE;
        }
    }

    record UrlHostIn(String arg, List<String> allowedHosts) implements Condition {

        public UrlHostIn {
            allowedHosts = List.copyOf(allowedHosts);
        }

        @Override
        public EvalResult evaluateValue(Object raw) {
            if (!(raw instanceof String text)) {
                return EvalResult.UNEVALUABLE;
            }
            URI uri;
            try {
                uri = new URI(text);
            }
            catch (URISyntaxException e) {
                return EvalResult.UNEVALUABLE;
            }
            String scheme = uri.getScheme();
            if (scheme == null) {
                return EvalResult.UNEVALUABLE;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return EvalResult.UNEVALUABLE;
            }
            if (uri.getRawUserInfo() != null) {
                return EvalResult.UNEVALUABLE;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return EvalResult.UNEVALUABLE;
            }
            String lowerHost = host.toLowerCase(Locale.ROOT);
            for (String pattern : allowedHosts) {
                if (pattern.startsWith("*.")) {
                    String suffix = pattern.substring(1);
                    if (lowerHost.length() > suffix.length() && lowerHost.endsWith(suffix)) {
                        return EvalResult.TRUE;
                    }
                }
                else if (lowerHost.equals(pattern)) {
                    return EvalResult.TRUE;
                }
            }
            return EvalResult.FALSE;
        }
    }

    static boolean isSupportedScalar(Object value) {
        if (value instanceof String || value instanceof Boolean) {
            return true;
        }
        return value instanceof Number number && toBigDecimal(number) != null;
    }

    static EvalResult compareEqual(Object actual, Object expected) {
        if (actual instanceof Number actualNum && expected instanceof Number expectedNum) {
            BigDecimal a = toBigDecimal(actualNum);
            BigDecimal b = toBigDecimal(expectedNum);
            if (a == null || b == null) {
                return EvalResult.UNEVALUABLE;
            }
            return a.compareTo(b) == 0 ? EvalResult.TRUE : EvalResult.FALSE;
        }
        if (actual instanceof String actualStr && expected instanceof String expectedStr) {
            return actualStr.equals(expectedStr) ? EvalResult.TRUE : EvalResult.FALSE;
        }
        if (actual instanceof Boolean actualBool && expected instanceof Boolean expectedBool) {
            return actualBool.equals(expectedBool) ? EvalResult.TRUE : EvalResult.FALSE;
        }
        return EvalResult.UNEVALUABLE;
    }

    static BigDecimal toBigDecimal(Number number) {
        if (number instanceof BigDecimal bd) {
            return bd;
        }
        if (number instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (number instanceof Byte || number instanceof Short || number instanceof Integer || number instanceof Long) {
            return BigDecimal.valueOf(number.longValue());
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value)) {
            return null;
        }
        return BigDecimal.valueOf(value);
    }
}
