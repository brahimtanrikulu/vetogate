package dev.vetogate.gateway.pii;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * PII masking settings ({@code vetogate.pii}).
 *
 * @param enabled   enables PII masking for tool results and human-facing approval views
 * @param mode      masking style ({@link PiiMaskMode#PARTIAL} keeps a hint; {@link PiiMaskMode#FULL} redacts fully)
 * @param detectors enabled detector names (defaults to all built-in detectors)
 * @param tools     glob patterns over namespaced tool names ({@code upstream.tool}) subject to masking
 * @param custom    custom regex detectors ({@code name -> Java regex}); names must match {@code [a-z0-9_]{1,32}}
 */
@ConfigurationProperties("vetogate.pii")
public record PiiProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("PARTIAL") PiiMaskMode mode,
        @DefaultValue({ "email", "phone", "card", "iban", "tr_id" }) Set<String> detectors,
        @DefaultValue("*") List<String> tools,
        Map<String, String> custom) {

    /** Built-in detector identifiers. */
    public static final Set<String> BUILT_IN_DETECTORS = Set.of("email", "phone", "card", "iban", "tr_id");

    /** Default tool glob list matching every tool. */
    public static final List<String> DEFAULT_TOOLS = List.of("*");

    private static final Pattern CUSTOM_NAME_PATTERN = Pattern.compile("[a-z0-9_]{1,32}");

    public PiiProperties {
        mode = mode == null ? PiiMaskMode.PARTIAL : mode;

        if (custom == null || custom.isEmpty()) {
            custom = Map.of();
        }
        else {
            Map<String, String> validatedCustom = new LinkedHashMap<>();
            custom.forEach((rawName, regex) -> {
                if (rawName == null || !CUSTOM_NAME_PATTERN.matcher(rawName).matches()) {
                    throw new IllegalArgumentException(
                            "Invalid custom PII detector name '" + rawName + "': must match [a-z0-9_]{1,32}");
                }
                if (BUILT_IN_DETECTORS.contains(rawName)) {
                    throw new IllegalArgumentException(
                            "Custom PII detector name conflicts with built-in detector: " + rawName);
                }
                if (regex == null || regex.isBlank()) {
                    throw new IllegalArgumentException(
                            "Custom PII detector '" + rawName + "' regex must not be blank");
                }
                try {
                    Pattern.compile(regex);
                }
                catch (PatternSyntaxException e) {
                    throw new IllegalArgumentException(
                            "Invalid regex for custom PII detector '" + rawName + "': " + e.getDescription(), e);
                }
                validatedCustom.put(rawName, regex);
            });
            custom = Collections.unmodifiableMap(validatedCustom);
        }

        if (detectors == null) {
            detectors = BUILT_IN_DETECTORS;
        }
        else {
            Set<String> validatedDetectors = new LinkedHashSet<>();
            for (String raw : detectors) {
                String name = raw == null ? "" : raw.trim();
                if (name.isEmpty() || (!BUILT_IN_DETECTORS.contains(name) && !custom.containsKey(name))) {
                    throw new IllegalArgumentException("Unknown PII detector: '" + raw + "'");
                }
                validatedDetectors.add(name);
            }
            detectors = Collections.unmodifiableSet(validatedDetectors);
        }

        if (tools == null) {
            tools = DEFAULT_TOOLS;
        }
        else {
            List<String> validatedTools = new ArrayList<>(tools.size());
            for (String raw : tools) {
                if (raw == null || raw.isBlank()) {
                    throw new IllegalArgumentException("vetogate.pii.tools entries must not be blank");
                }
                validatedTools.add(raw.trim());
            }
            tools = List.copyOf(validatedTools);
        }
    }

    /** Returns default disabled PII settings. */
    public static PiiProperties disabled() {
        return new PiiProperties(false, PiiMaskMode.PARTIAL, BUILT_IN_DETECTORS, DEFAULT_TOOLS, Map.of());
    }
}
