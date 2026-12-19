package dev.vetogate.gateway.policy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;

/**
 * Pure Java {@link PolicyDecider} that routes visibility and evaluation decisions to a tenant's
 * configured {@link PolicyDecider} (falling back to the global decider when a tenant has no
 * dedicated policy) and prefixes decision policy versions with {@code tenant:<id>/}.
 * <p>
 * Fails closed whenever the caller's tenant is missing or unknown.
 */
public class TenantPolicyRouter implements PolicyDecider {

    private final PolicyDecider globalDecider;

    private final Map<String, PolicyDecider> tenantDeciders;

    private final Map<String, String> mergedPins;

    public TenantPolicyRouter(PolicyDecider globalDecider, Map<String, PolicyDecider> tenantDeciders) {
        this.globalDecider = Objects.requireNonNull(globalDecider, "globalDecider");
        Objects.requireNonNull(tenantDeciders, "tenantDeciders");
        this.tenantDeciders = Collections.unmodifiableMap(new LinkedHashMap<>(tenantDeciders));
        this.mergedPins = mergePins(globalDecider, this.tenantDeciders);
    }

    @Override
    public String policyVersion() {
        return globalDecider.policyVersion();
    }

    @Override
    public Map<String, String> pins() {
        return mergedPins;
    }

    @Override
    public Decision evaluate(
            CallerContext caller,
            String toolName,
            Map<String, Object> arguments,
            McpSchema.ToolAnnotations annotations,
            Risk pinFloor) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");
        String tenantId = caller.tenantId();
        PolicyDecider decider = tenantId == null ? null : tenantDeciders.get(tenantId);
        if (decider == null) {
            return new Decision(
                    Effect.DENY,
                    Risk.HIGH,
                    null,
                    "Unknown or missing tenant",
                    globalDecider.policyVersion());
        }
        Decision decision = decider.evaluate(caller, toolName, arguments, annotations, pinFloor);
        return withTenantPrefix(tenantId, decision);
    }

    @Override
    public Optional<String> ruleDescription(String tenantId, String ruleId) {
        PolicyDecider decider = tenantId == null ? null : tenantDeciders.get(tenantId);
        return decider == null ? Optional.empty() : decider.ruleDescription(tenantId, ruleId);
    }

    @Override
    public boolean isVisible(CallerContext caller, String toolName) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");
        String tenantId = caller.tenantId();
        PolicyDecider decider = tenantId == null ? null : tenantDeciders.get(tenantId);
        if (decider == null) {
            return false;
        }
        return decider.isVisible(caller, toolName);
    }

    private static Decision withTenantPrefix(String tenantId, Decision decision) {
        String prefix = "tenant:" + tenantId + "/";
        String version = decision.policyVersion();
        if (version.startsWith(prefix)) {
            return decision;
        }
        return new Decision(
                decision.effect(),
                decision.risk(),
                decision.ruleId(),
                decision.reason(),
                prefix + version);
    }

    private static Map<String, String> mergePins(
            PolicyDecider globalDecider,
            Map<String, PolicyDecider> tenantDeciders) {
        Map<String, String> pins = new LinkedHashMap<>(globalDecider.pins());
        for (Map.Entry<String, PolicyDecider> entry : tenantDeciders.entrySet()) {
            String tenantId = entry.getKey();
            PolicyDecider decider = entry.getValue();
            if (decider == globalDecider) {
                continue;
            }
            for (Map.Entry<String, String> pin : decider.pins().entrySet()) {
                String existing = pins.putIfAbsent(pin.getKey(), pin.getValue());
                if (existing != null && !existing.equals(pin.getValue())) {
                    throw new IllegalStateException("Conflicting schema pin for tool '" + pin.getKey()
                            + "' in tenant '" + tenantId + "' policy");
                }
            }
        }
        return Collections.unmodifiableMap(pins);
    }
}
