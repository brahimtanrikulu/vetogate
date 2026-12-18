package dev.vetogate.gateway.budget;

import java.util.Objects;

/**
 * Per-tenant budget settings that {@link BudgetService} needs.
 * <p>
 * Implemented by {@code TenancyProperties}; defined here so the budget package does not depend on
 * the tenancy package.
 */
public interface TenantBudgetLimits {

    /** Returns {@code true} when budget keys and circuits are scoped per tenant. */
    boolean enabled();

    /** Returns the effective limits for {@code tenantId}, falling back to {@code globalLimits}. */
    BudgetProperties.Limits resolveLimits(String tenantId, BudgetProperties.Limits globalLimits);

    /** Returns settings with tenancy disabled: global limits apply and keys are not tenant-scoped. */
    static TenantBudgetLimits disabled() {
        return new TenantBudgetLimits() {
            @Override
            public boolean enabled() {
                return false;
            }

            @Override
            public BudgetProperties.Limits resolveLimits(String tenantId, BudgetProperties.Limits globalLimits) {
                return Objects.requireNonNull(globalLimits, "globalLimits");
            }
        };
    }
}
