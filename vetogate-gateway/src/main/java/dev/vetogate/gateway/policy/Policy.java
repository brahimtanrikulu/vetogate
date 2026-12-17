package dev.vetogate.gateway.policy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validated and compiled policy document.
 *
 * @param version       human-readable version label from YAML
 * @param policyVersion full version string in {@code version@<sha256-first-12-hex>} format
 * @param rules         rules evaluated in order
 * @param pins          catalog tool name to expected SHA-256 (lowercase hex)
 */
public record Policy(String version, String policyVersion, List<Rule> rules, Map<String, String> pins) {

    public Policy {
        rules = List.copyOf(rules);
        pins = Collections.unmodifiableMap(new LinkedHashMap<>(pins));
    }
}
