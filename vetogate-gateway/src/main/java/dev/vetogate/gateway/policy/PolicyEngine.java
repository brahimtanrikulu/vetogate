package dev.vetogate.gateway.policy;

import java.util.Map;
import java.util.Objects;

import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;

/**
 * Saf Java politika karar motoru (Spring'e bağımlı değil).
 * <p>
 * Kuralları tanımlandıkları sırayla değerlendirir; ilk eşleşen kural karar verir.
 * Eşleşen kural yoksa deny-by-default uygulanır. Değerlendirilemeyen koşul anında
 * fail-closed ret üretir.
 */
public class PolicyEngine {

    private final Policy policy;

    public PolicyEngine(Policy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    public String policyVersion() {
        return policy.policyVersion();
    }

    /** Policy dosyasındaki sabit schema pin'leri ({@code katalogAdı -> sha256}). */
    public Map<String, String> pins() {
        return policy.pins();
    }

    /**
     * Bir {@code tools/call} isteğini değerlendirir.
     *
     * @param caller      çağıran ajan ve kullanıcı bağlamı
     * @param toolName    katalog araç adı ({@code upstream.tool})
     * @param arguments   çağrı argümanları ({@code null} olabilir)
     * @param annotations aracın upstream annotation'ları ({@code null} olabilir)
     * @param pinFloor    schema pin taban riski ({@code null} ise {@link Risk#LOW})
     */
    public Decision evaluate(
            CallerContext caller,
            String toolName,
            Map<String, Object> arguments,
            McpSchema.ToolAnnotations annotations,
            Risk pinFloor) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");
        Risk effectivePinFloor = pinFloor == null ? Risk.LOW : pinFloor;

        for (Rule rule : policy.rules()) {
            if (!rule.matchesTarget(caller, toolName)) {
                continue;
            }
            boolean allConditionsMatch = true;
            for (Condition condition : rule.when()) {
                Condition.EvalResult result = condition.evaluate(arguments);
                if (result == Condition.EvalResult.UNEVALUABLE) {
                    return new Decision(Effect.DENY, Risk.HIGH, rule.id(),
                            "Koşul değerlendirilemedi: " + condition.arg(), policy.policyVersion());
                }
                if (result == Condition.EvalResult.FALSE) {
                    allConditionsMatch = false;
                    break;
                }
            }
            if (!allConditionsMatch) {
                continue;
            }
            if (rule.effect() == Effect.DENY) {
                String reason = rule.description() != null ? rule.description() : "Kural reddetti: " + rule.id();
                return new Decision(Effect.DENY, Risk.HIGH, rule.id(), reason, policy.policyVersion());
            }
            Risk risk = Risk.max(resolveAllowRisk(rule, annotations), effectivePinFloor);
            String reason = rule.description() != null ? rule.description() : "Kural izin verdi: " + rule.id();
            return new Decision(Effect.ALLOW, risk, rule.id(), reason, policy.policyVersion());
        }

        return new Decision(Effect.DENY, Risk.HIGH, null,
                "Eşleşen kural yok (deny-by-default)", policy.policyVersion());
    }

    /**
     * Bir aracın {@code tools/list} yanıtında bu çağırana görünüp görünmeyeceğini belirler.
     * <p>
     * Kurallar sırayla taranır: koşulsuz kural izin/ret sonucunu hemen belirler; koşullu
     * {@code allow} görünür kılar; koşullu {@code deny} atlanır. Hiç eşleşme yoksa görünmez.
     */
    public boolean isVisible(CallerContext caller, String toolName) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");
        for (Rule rule : policy.rules()) {
            if (!rule.matchesTarget(caller, toolName)) {
                continue;
            }
            if (rule.when().isEmpty()) {
                return rule.effect() == Effect.ALLOW;
            }
            if (rule.effect() == Effect.ALLOW) {
                return true;
            }
            // Koşullu deny: bazı argümanlar hâlâ izinli olabilir; sonraki kurallara devam et.
        }
        return false;
    }

    private static Risk resolveAllowRisk(Rule rule, McpSchema.ToolAnnotations annotations) {
        // YAML'de risk yazıyorsa her zaman üstündür; annotation onu değiştiremez.
        if (rule.risk() != null) {
            return rule.risk();
        }
        // readOnlyHint riski asla düşürmez (upstream'e güvenilmez); yalnız destructiveHint yükseltir.
        if (annotations != null && Boolean.TRUE.equals(annotations.destructiveHint())) {
            return Risk.HIGH;
        }
        return Risk.MEDIUM;
    }
}
