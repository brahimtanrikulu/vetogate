package dev.vetogate.gateway.policy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads and validates a YAML policy file and compiles it into a {@link Policy}.
 * <p>
 * Any violation — such as unknown fields, missing required fields, type mismatches, or
 * invalid regular expressions — throws {@link IllegalStateException} at startup (fail-closed).
 */
public final class PolicyLoader {

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private static final Set<String> ROOT_KEYS = Set.of("version", "rules", "pins");

    private static final Set<String> RULE_KEYS = Set.of(
            "id", "description", "tools", "agents", "users", "when", "effect", "risk");

    private static final Set<String> CONDITION_KEYS = Set.of("arg", "op", "value");

    private static final Pattern RULE_ID = Pattern.compile("[a-z0-9-]+");

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    private static final List<Glob> DEFAULT_WILDCARD = List.of(Glob.compile("*"));

    private PolicyLoader() {
    }

    /** Loads YAML text content as UTF-8. */
    public static Policy load(String yaml) {
        if (yaml == null) {
            throw new IllegalStateException("Policy content cannot be null");
        }
        return load(yaml.getBytes(StandardCharsets.UTF_8));
    }

    /** Loads a policy from raw file bytes and computes the {@code version@hash12} identifier. */
    public static Policy load(byte[] content) {
        if (content == null || content.length == 0) {
            throw new IllegalStateException("Policy file cannot be empty");
        }
        Object parsed;
        try {
            parsed = YAML.readValue(content, Object.class);
        }
        catch (JacksonException e) {
            throw new IllegalStateException("Failed to parse policy YAML: " + e.getOriginalMessage(), e);
        }
        if (!(parsed instanceof Map<?, ?> rawRoot)) {
            throw new IllegalStateException("Policy file must be a valid YAML object");
        }
        Map<String, Object> root = asStringKeyMap(rawRoot, "Policy root");
        rejectUnknownKeys(root, ROOT_KEYS, "Policy root");

        String version = requireNonBlankString(root.get("version"), "Policy 'version' field is required and cannot be blank");
        String policyVersion = version + "@" + sha256Prefix12(content);

        if (!root.containsKey("rules") || root.get("rules") == null) {
            throw new IllegalStateException("Policy 'rules' field is required");
        }
        List<Rule> rules = parseRules(root.get("rules"));
        Map<String, String> pins = parsePins(root.get("pins"));
        return new Policy(version, policyVersion, rules, pins);
    }

    private static List<Rule> parseRules(Object rawRules) {
        if (!(rawRules instanceof List<?> list)) {
            throw new IllegalStateException("Policy 'rules' field must be a list");
        }
        List<Rule> rules = new ArrayList<>(list.size());
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            String fallbackLabel = "Rule #" + (i + 1);
            if (!(list.get(i) instanceof Map<?, ?> rawRule)) {
                throw new IllegalStateException(fallbackLabel + ": must be a valid YAML object");
            }
            Map<String, Object> map = asStringKeyMap(rawRule, fallbackLabel);
            String id = parseRuleId(map.get("id"), fallbackLabel);
            if (!seenIds.add(id)) {
                throw new IllegalStateException("Duplicate rule ID: '" + id + "'");
            }
            String label = "Rule '" + id + "'";
            rejectUnknownKeys(map, RULE_KEYS, label);

            String description = optionalString(map.get("description"), label + ": 'description' must be a string");
            List<Glob> tools = parseRequiredGlobs(map.get("tools"), label, "tools");
            List<Glob> agents = parseOptionalGlobs(map.get("agents"), label, "agents");
            List<Glob> users = parseOptionalGlobs(map.get("users"), label, "users");
            Effect effect = parseEffect(map.get("effect"), label);
            Risk risk = parseRisk(map.get("risk"), effect, label);
            List<Condition> when = parseConditions(map.get("when"), label);

            rules.add(new Rule(id, description, tools, agents, users, when, effect, risk));
        }
        return rules;
    }

    private static String parseRuleId(Object rawId, String fallbackLabel) {
        if (!(rawId instanceof String id) || !RULE_ID.matcher(id).matches()) {
            throw new IllegalStateException(fallbackLabel + ": 'id' is required and must match [a-z0-9-]+");
        }
        return id;
    }

    private static List<Glob> parseRequiredGlobs(Object raw, String label, String field) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalStateException(label + ": '" + field + "' field is required and must contain at least one glob");
        }
        return compileGlobs(list, label, field);
    }

    private static List<Glob> parseOptionalGlobs(Object raw, String label, String field) {
        if (raw == null) {
            return DEFAULT_WILDCARD;
        }
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalStateException(label + ": '" + field + "' field must be a non-empty list");
        }
        return compileGlobs(list, label, field);
    }

    private static List<Glob> compileGlobs(List<?> list, String label, String field) {
        List<Glob> globs = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new IllegalStateException(label + ": '" + field + "' entries must be non-blank strings");
            }
            globs.add(Glob.compile(text));
        }
        return globs;
    }

    private static Effect parseEffect(Object raw, String label) {
        if (raw == null) {
            throw new IllegalStateException(label + ": 'effect' field is required");
        }
        if (!(raw instanceof String text)) {
            throw new IllegalStateException(label + ": invalid 'effect' value (must be allow or deny)");
        }
        return switch (text) {
            case "allow" -> Effect.ALLOW;
            case "deny" -> Effect.DENY;
            default -> throw new IllegalStateException(
                    label + ": invalid 'effect' value: '" + text + "' (must be allow or deny)");
        };
    }

    private static Risk parseRisk(Object raw, Effect effect, String label) {
        if (raw == null) {
            return null;
        }
        if (effect == Effect.DENY) {
            throw new IllegalStateException(label + ": 'risk' cannot be specified on a 'deny' rule");
        }
        if (!(raw instanceof String text)) {
            throw new IllegalStateException(label + ": invalid 'risk' value (must be LOW, MEDIUM, or HIGH)");
        }
        return switch (text) {
            case "LOW" -> Risk.LOW;
            case "MEDIUM" -> Risk.MEDIUM;
            case "HIGH" -> Risk.HIGH;
            default -> throw new IllegalStateException(
                    label + ": invalid 'risk' value: '" + text + "' (must be LOW, MEDIUM, or HIGH)");
        };
    }

    private static List<Condition> parseConditions(Object rawWhen, String ruleLabel) {
        if (rawWhen == null) {
            return List.of();
        }
        if (!(rawWhen instanceof List<?> list)) {
            throw new IllegalStateException(ruleLabel + ": 'when' field must be a list");
        }
        List<Condition> conditions = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            String condLabel = ruleLabel + ", when[" + i + "]";
            if (!(list.get(i) instanceof Map<?, ?> rawCond)) {
                throw new IllegalStateException(condLabel + ": must be a valid YAML object");
            }
            Map<String, Object> map = asStringKeyMap(rawCond, condLabel);
            rejectUnknownKeys(map, CONDITION_KEYS, condLabel);

            String arg = requireNonBlankString(map.get("arg"), condLabel + ": 'arg' field is required and cannot be blank");
            String opName = requireNonBlankString(map.get("op"), condLabel + ": 'op' field is required");
            Condition.Op op = Condition.Op.fromYaml(opName)
                    .orElseThrow(() -> new IllegalStateException(condLabel + ": invalid 'op' value: '" + opName + "'"));
            Object value = map.get("value");
            if (value == null) {
                throw new IllegalStateException(condLabel + ": 'value' field is required");
            }
            conditions.add(compileCondition(arg, op, value, condLabel));
        }
        return conditions;
    }

    private static Condition compileCondition(String arg, Condition.Op op, Object value, String condLabel) {
        return switch (op) {
            case GT, GTE, LT, LTE -> {
                if (!(value instanceof Number number)) {
                    throw new IllegalStateException(
                            condLabel + ": 'value' for '" + op.yamlName() + "' must be a number");
                }
                BigDecimal threshold = Condition.toBigDecimal(number);
                if (threshold == null) {
                    throw new IllegalStateException(
                            condLabel + ": 'value' for '" + op.yamlName() + "' must be a finite number");
                }
                yield new Condition.NumericCompare(arg, op, threshold);
            }
            case EQ, NE -> {
                Object scalar = normalizeScalar(value, condLabel + ": 'value' for '" + op.yamlName()
                        + "' must be a scalar (string, number, or boolean)");
                yield new Condition.Equality(arg, op == Condition.Op.NE, scalar);
            }
            case IN, NOT_IN -> {
                if (!(value instanceof List<?> rawList)) {
                    throw new IllegalStateException(
                            condLabel + ": 'value' for '" + op.yamlName() + "' must be a list");
                }
                List<Object> normalized = new ArrayList<>(rawList.size());
                for (Object item : rawList) {
                    normalized.add(normalizeScalar(item, condLabel + ": list entries for '" + op.yamlName()
                            + "' must be strings, numbers, or booleans"));
                }
                yield new Condition.Membership(arg, op == Condition.Op.NOT_IN, normalized);
            }
            case MATCHES -> {
                if (!(value instanceof String regex)) {
                    throw new IllegalStateException(condLabel + ": 'value' for 'matches' must be a string");
                }
                try {
                    yield new Condition.RegexMatch(arg, Pattern.compile(regex));
                }
                catch (PatternSyntaxException e) {
                    throw new IllegalStateException(
                            condLabel + ": invalid 'matches' regex: " + e.getMessage(), e);
                }
            }
            case URL_HOST_IN -> {
                if (!(value instanceof List<?> rawList)) {
                    throw new IllegalStateException(condLabel + ": 'value' for 'url_host_in' must be a list");
                }
                List<String> hosts = new ArrayList<>(rawList.size());
                for (Object item : rawList) {
                    if (!(item instanceof String host) || host.isBlank() || "*.".equals(host.trim())) {
                        throw new IllegalStateException(
                                condLabel + ": 'url_host_in' entries must be valid hostname patterns");
                    }
                    hosts.add(host.toLowerCase(Locale.ROOT));
                }
                yield new Condition.UrlHostIn(arg, hosts);
            }
        };
    }

    private static Map<String, String> parsePins(Object rawPins) {
        if (rawPins == null) {
            return Map.of();
        }
        if (!(rawPins instanceof Map<?, ?> rawMap)) {
            throw new IllegalStateException("Policy 'pins' field must be a map");
        }
        Map<String, String> pins = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String toolName) || toolName.isBlank()) {
                throw new IllegalStateException("Policy 'pins' keys must be non-blank tool names");
            }
            if (!(entry.getValue() instanceof String hash) || !SHA256_HEX.matcher(hash).matches()) {
                throw new IllegalStateException("Policy 'pins." + toolName
                        + "' must be a valid 64-character lowercase SHA-256 hex string");
            }
            pins.put(toolName, hash);
        }
        return pins;
    }

    private static Object normalizeScalar(Object value, String errorMessage) {
        if (value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Number number) {
            BigDecimal decimal = Condition.toBigDecimal(number);
            if (decimal != null) {
                return decimal;
            }
        }
        throw new IllegalStateException(errorMessage);
    }

    private static Map<String, Object> asStringKeyMap(Map<?, ?> raw, String label) {
        Map<String, Object> result = new LinkedHashMap<>(raw.size());
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalStateException(label + ": field names must be strings");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static void rejectUnknownKeys(Map<String, Object> map, Set<String> allowed, String label) {
        for (String key : map.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalStateException(label + ": unknown field '" + key + "'");
            }
        }
    }

    private static String requireNonBlankString(Object raw, String errorMessage) {
        if (!(raw instanceof String text) || text.isBlank()) {
            throw new IllegalStateException(errorMessage);
        }
        return text;
    }

    private static String optionalString(Object raw, String errorMessage) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text)) {
            throw new IllegalStateException(errorMessage);
        }
        return text;
    }

    private static String sha256Prefix12(byte[] content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            return HexFormat.of().formatHex(digest).substring(0, 12);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
