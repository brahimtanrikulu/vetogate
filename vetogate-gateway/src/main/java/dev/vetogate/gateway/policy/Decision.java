package dev.vetogate.gateway.policy;

import java.util.Objects;

/**
 * Politika motorunun tek bir {@code tools/call} isteği için verdiği karar.
 *
 * @param effect        izin ya da ret
 * @param risk          hesaplanan risk düzeyi
 * @param ruleId        kararı veren kural kimliği; deny-by-default durumunda {@code null}
 * @param reason        iç gerekçe (log ve denetim için; ajana doğrudan dönülmez)
 * @param policyVersion kararın verildiği politika sürümü ({@code version@hash12})
 */
public record Decision(Effect effect, Risk risk, String ruleId, String reason, String policyVersion) {

    public Decision {
        Objects.requireNonNull(effect, "effect");
        Objects.requireNonNull(risk, "risk");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(policyVersion, "policyVersion");
    }
}
