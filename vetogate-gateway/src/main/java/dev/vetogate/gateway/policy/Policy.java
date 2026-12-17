package dev.vetogate.gateway.policy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Doğrulanmış ve derlenmiş politika belgesi.
 *
 * @param version       YAML'deki insan okunur sürüm etiketi
 * @param policyVersion {@code version@<sha256-ilk-12-hex>} biçimindeki tam sürüm
 * @param rules         sırayla değerlendirilen kurallar
 * @param pins          katalog araç adı → beklenen SHA-256 (hex, küçük harf)
 */
public record Policy(String version, String policyVersion, List<Rule> rules, Map<String, String> pins) {

    public Policy {
        rules = List.copyOf(rules);
        pins = Collections.unmodifiableMap(new LinkedHashMap<>(pins));
    }
}
