package dev.vetogate.gateway.policy;

import java.util.Objects;

/**
 * Policy engine decision for a single {@code tools/call} request.
 *
 * @param effect        allow or deny
 * @param risk          computed risk level
 * @param ruleId        ID of the matching rule, or {@code null} on deny-by-default
 * @param reason        internal reason (for logs and audit; not returned directly to agents)
 * @param policyVersion policy version under which the decision was made ({@code version@hash12})
 */
public record Decision(Effect effect, Risk risk, String ruleId, String reason, String policyVersion) {

    public Decision {
        Objects.requireNonNull(effect, "effect");
        Objects.requireNonNull(risk, "risk");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(policyVersion, "policyVersion");
    }
}
