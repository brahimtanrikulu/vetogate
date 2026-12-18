package dev.vetogate.gateway.pii;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in PII detectors in fixed application order.
 * <p>
 * {@link #IBAN} and {@link #CARD} run before {@link #PHONE} and {@link #TR_ID} so long structured
 * identifiers are never partially consumed by shorter numeric detectors.
 */
public enum BuiltInPiiDetector implements PiiDetector {

    IBAN("iban", Pattern.compile(
            "(?<![A-Za-z0-9])[A-Z]{2}[0-9]{2}(?:(?: [A-Z0-9]{4}){2,7}(?: [A-Z0-9]{1,4})?|[A-Z0-9]{11,30})(?![A-Za-z0-9@])")) {
        @Override
        boolean isValid(String text, int start, int end, String candidate) {
            return isValidIban(candidate);
        }

        @Override
        String maskPartial(String matched) {
            String compact = stripChars(matched, ' ');
            return compact.substring(0, 4) + "****" + compact.substring(compact.length() - 4);
        }
    },

    CARD("card", Pattern.compile(
            "(?<![0-9A-Za-z+])[0-9](?:[ -]?[0-9]){12,18}(?![0-9A-Za-z@])")) {
        @Override
        boolean isValid(String text, int start, int end, String candidate) {
            return isValidCard(text, start, end, candidate);
        }

        @Override
        String maskPartial(String matched) {
            String digits = extractDigits(matched);
            return "**** " + digits.substring(digits.length() - 4);
        }
    },

    EMAIL("email", Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}(?![A-Za-z0-9-])")) {
        @Override
        boolean isValid(String text, int start, int end, String candidate) {
            return isValidEmail(candidate);
        }

        @Override
        String maskPartial(String matched) {
            int at = matched.indexOf('@');
            return matched.charAt(0) + "***@" + matched.substring(at + 1);
        }
    },

    PHONE("phone", Pattern.compile(
            "(?<![0-9A-Za-z+])(?:\\+[1-9](?:[ .\\-()]{0,2}[0-9]){7,14}|05(?:[ .\\-()]{0,2}[0-9]){9})(?![0-9A-Za-z])")) {
        @Override
        boolean isValid(String text, int start, int end, String candidate) {
            return isValidPhone(candidate);
        }

        @Override
        String maskPartial(String matched) {
            return maskPhonePartial(matched);
        }
    },

    TR_ID("tr_id", Pattern.compile(
            "(?<![0-9A-Za-z])[1-9][0-9]{10}(?![0-9A-Za-z])")) {
        @Override
        boolean isValid(String text, int start, int end, String candidate) {
            return isValidTckn(candidate);
        }

        @Override
        String maskPartial(String matched) {
            return matched.substring(0, 2) + "*******" + matched.substring(9);
        }
    };

    private final String detectorName;

    private final Pattern pattern;

    BuiltInPiiDetector(String detectorName, Pattern pattern) {
        this.detectorName = detectorName;
        this.pattern = pattern;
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
            String candidate = matcher.group();
            if (isValid(text, start, end, candidate)) {
                matches.add(new Match(start, end, candidate));
            }
        }
        return matches;
    }

    @Override
    public String mask(String matched, PiiMaskMode mode) {
        Objects.requireNonNull(matched, "matched");
        Objects.requireNonNull(mode, "mode");
        return mode == PiiMaskMode.FULL
                ? "[REDACTED:" + detectorName + "]"
                : maskPartial(matched);
    }

    abstract boolean isValid(String text, int start, int end, String candidate);

    abstract String maskPartial(String matched);

    private static boolean isValidIban(String candidate) {
        String compact = stripChars(candidate, ' ');
        int len = compact.length();
        if (len < 15 || len > 34) {
            return false;
        }
        String rearranged = compact.substring(4) + compact.substring(0, 4);
        int rem = 0;
        for (int i = 0; i < rearranged.length(); i++) {
            char c = rearranged.charAt(i);
            if (isAsciiDigit(c)) {
                rem = (rem * 10 + (c - '0')) % 97;
            }
            else if (c >= 'A' && c <= 'Z') {
                int val = c - 'A' + 10;
                rem = (rem * 100 + val) % 97;
            }
            else {
                return false;
            }
        }
        return rem == 1;
    }

    private static boolean isValidCard(String text, int start, int end, String candidate) {
        boolean hasSpace = false;
        boolean hasDash = false;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c == ' ') {
                hasSpace = true;
            }
            else if (c == '-') {
                hasDash = true;
            }
        }
        if (hasSpace && hasDash) {
            return false;
        }
        if (hasDash) {
            if (start >= 2 && text.charAt(start - 1) == '-' && isAsciiAlphaNum(text.charAt(start - 2))) {
                return false;
            }
            if (end + 1 < text.length() && text.charAt(end) == '-' && isAsciiAlphaNum(text.charAt(end + 1))) {
                return false;
            }
        }
        String digits = extractDigits(candidate);
        if (digits.length() < 13 || digits.length() > 19) {
            return false;
        }
        return isValidLuhn(digits);
    }

    private static boolean isValidLuhn(String digits) {
        int sum = 0;
        boolean doubleDigit = false;
        boolean anyNonZero = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (d != 0) {
                anyNonZero = true;
            }
            if (doubleDigit) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleDigit = !doubleDigit;
        }
        return anyNonZero && (sum % 10 == 0);
    }

    private static boolean isValidEmail(String candidate) {
        int at = candidate.indexOf('@');
        if (at <= 0 || at != candidate.lastIndexOf('@')) {
            return false;
        }
        String local = candidate.substring(0, at);
        String domain = candidate.substring(at + 1);
        if (local.length() > 64 || domain.length() > 253) {
            return false;
        }
        if (local.startsWith(".") || local.endsWith(".") || local.contains("..")) {
            return false;
        }
        String[] labels = domain.split("\\.", -1);
        if (labels.length < 2) {
            return false;
        }
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                return false;
            }
        }
        String tld = labels[labels.length - 1];
        if (tld.length() < 2) {
            return false;
        }
        for (int i = 0; i < tld.length(); i++) {
            if (!isAsciiLetter(tld.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidPhone(String candidate) {
        int digits = 0;
        int parenDepth = 0;
        char prev = 0;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (isAsciiDigit(c)) {
                digits++;
            }
            else if (c == '(') {
                parenDepth++;
                if (parenDepth > 1) {
                    return false;
                }
            }
            else if (c == ')') {
                if (prev == '(') {
                    return false;
                }
                parenDepth--;
                if (parenDepth < 0) {
                    return false;
                }
            }
            else if ((c == ' ' || c == '-' || c == '.') && c == prev) {
                return false;
            }
            prev = c;
        }
        if (parenDepth != 0) {
            return false;
        }
        if (candidate.startsWith("+")) {
            return digits >= 8 && digits <= 15;
        }
        return candidate.startsWith("05") && digits == 11;
    }

    private static String maskPhonePartial(String candidate) {
        int totalDigits = 0;
        for (int i = 0; i < candidate.length(); i++) {
            if (isAsciiDigit(candidate.charAt(i))) {
                totalDigits++;
            }
        }
        int keepLeading;
        if (candidate.startsWith("+")) {
            int firstGroup = 0;
            for (int i = 1; i < candidate.length() && isAsciiDigit(candidate.charAt(i)); i++) {
                firstGroup++;
            }
            keepLeading = (firstGroup >= 1 && firstGroup <= 3 && firstGroup < totalDigits) ? firstGroup : 2;
        }
        else {
            keepLeading = 2;
        }

        StringBuilder sb = new StringBuilder(candidate.length());
        int digitIndex = 0;
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (isAsciiDigit(c)) {
                if (digitIndex < keepLeading || digitIndex >= totalDigits - 2) {
                    sb.append(c);
                }
                else {
                    sb.append('*');
                }
                digitIndex++;
            }
            else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isValidTckn(String candidate) {
        if (candidate.length() != 11 || candidate.charAt(0) == '0') {
            return false;
        }
        int[] d = new int[11];
        for (int i = 0; i < 11; i++) {
            char c = candidate.charAt(i);
            if (!isAsciiDigit(c)) {
                return false;
            }
            d[i] = c - '0';
        }
        int oddSum = d[0] + d[2] + d[4] + d[6] + d[8];
        int evenSum = d[1] + d[3] + d[5] + d[7];
        int tenth = Math.floorMod(oddSum * 7 - evenSum, 10);
        if (d[9] != tenth) {
            return false;
        }
        int eleventh = (oddSum + evenSum + d[9]) % 10;
        return d[10] == eleventh;
    }

    private static String stripChars(String value, char removed) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != removed) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String extractDigits(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (isAsciiDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isAsciiAlphaNum(char c) {
        return isAsciiDigit(c) || isAsciiLetter(c);
    }
}
