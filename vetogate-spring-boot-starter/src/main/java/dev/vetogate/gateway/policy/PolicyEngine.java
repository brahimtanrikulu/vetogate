package dev.vetogate.gateway.policy;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;

/**
 * Pure Java policy decision engine (no Spring dependencies).
 * <p>
 * Evaluates rules in definition order; the first matching rule decides.
 * If no rule matches, deny-by-default applies. An unevaluable condition immediately
 * produces a fail-closed deny.
 */
public class PolicyEngine implements PolicyDecider {

    private final Policy policy;

    public PolicyEngine(Policy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public String policyVersion() {
        return policy.policyVersion();
    }

    /** Static schema pins from the policy file ({@code catalogName -> sha256}). */
    @Override
    public Map<String, String> pins() {
        return policy.pins();
    }

    @Override
    public Optional<String> ruleDescription(String tenantId, String ruleId) {
        if (ruleId == null) {
            return Optional.empty();
        }
        return policy.rules().stream()
                .filter(rule -> ruleId.equals(rule.id()))
                .map(Rule::description)
                .filter(description -> description != null && !description.isBlank())
                .findFirst();
    }

    /**
     * Evaluates a {@code tools/call} request.
     *
     * @param caller      calling agent and user context
     * @param toolName    catalog tool name ({@code upstream.tool})
     * @param arguments   call arguments (may be {@code null})
     * @param annotations upstream tool annotations (may be {@code null})
     * @param pinFloor    schema pin risk floor ({@link Risk#LOW} if {@code null})
     */
    @Override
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
                            "Condition could not be evaluated: " + condition.arg(), policy.policyVersion());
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
                String reason = rule.description() != null ? rule.description() : "Denied by rule: " + rule.id();
                return new Decision(Effect.DENY, Risk.HIGH, rule.id(), reason, policy.policyVersion());
            }
            Risk risk = Risk.max(resolveAllowRisk(rule, annotations), effectivePinFloor);
            String reason = rule.description() != null ? rule.description() : "Allowed by rule: " + rule.id();
            return new Decision(Effect.ALLOW, risk, rule.id(), reason, policy.policyVersion());
        }

        return new Decision(Effect.DENY, Risk.HIGH, null,
                "No matching rule (deny-by-default)", policy.policyVersion());
    }

    /**
     * Determines whether a tool should be visible to this caller in a {@code tools/list} response.
     * <p>
     * Rules are scanned in order: an unconditional rule decides immediately; a conditional
     * {@code allow} makes the tool visible; a conditional {@code deny} is skipped. If nothing
     * matches, the tool is hidden.
     */
    @Override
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
            // Conditional deny: some argument combinations may still be allowed; keep scanning.
        }
        return false;
    }

    private static Risk resolveAllowRisk(Rule rule, McpSchema.ToolAnnotations annotations) {
        // Explicit risk in YAML always takes precedence; annotations cannot override it.
        if (rule.risk() != null) {
            return rule.risk();
        }
        // readOnlyHint never lowers risk (upstreams are untrusted); only destructiveHint raises it.
        if (annotations != null && Boolean.TRUE.equals(annotations.destructiveHint())) {
            return Risk.HIGH;
        }
        return Risk.MEDIUM;
    }
}
