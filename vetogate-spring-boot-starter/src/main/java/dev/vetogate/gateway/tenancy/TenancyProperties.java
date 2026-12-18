package dev.vetogate.gateway.tenancy;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import dev.vetogate.gateway.budget.BudgetProperties;
import dev.vetogate.gateway.budget.TenantBudgetLimits;
import dev.vetogate.gateway.security.TenantClaims;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Multi-tenant isolation settings ({@code vetogate.tenancy}).
 * <p>
 * Disabled by default so single-tenant deployments keep their existing behavior unchanged.
 * When enabled, every authenticated caller must present a JWT whose configured {@code claim}
 * matches one of the declared {@code tenants}.
 *
 * @param enabled enables multi-tenant isolation across identity, policy, catalog, budget, approvals, and audit
 * @param claim   JWT claim name carrying the tenant identifier (defaults to {@value #DEFAULT_CLAIM})
 * @param tenants tenant definitions keyed by tenant ID ({@code [a-z0-9][a-z0-9-]{0,62}})
 */
@ConfigurationProperties("vetogate.tenancy")
public record TenancyProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue(DEFAULT_CLAIM) String claim,
        Map<String, Tenant> tenants) implements TenantClaims, TenantBudgetLimits {

    /** Default JWT claim name carrying the tenant identifier. */
    public static final String DEFAULT_CLAIM = "tenant";

    /** Allowed tenant ID format: 1-63 lowercase letters, digits, or hyphens, starting with a letter or digit. */
    public static final Pattern TENANT_ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");

    public TenancyProperties {
        if (claim == null) {
            claim = DEFAULT_CLAIM;
        }
        else {
            claim = claim.trim();
            if (claim.isEmpty()) {
                throw new IllegalArgumentException("vetogate.tenancy.claim must not be blank");
            }
        }

        if (tenants == null || tenants.isEmpty()) {
            tenants = Map.of();
        }
        else {
            Map<String, Tenant> normalized = new LinkedHashMap<>();
            for (Map.Entry<String, Tenant> entry : tenants.entrySet()) {
                String tenantId = entry.getKey();
                if (tenantId == null || !TENANT_ID_PATTERN.matcher(tenantId).matches()) {
                    throw new IllegalArgumentException(
                            "Invalid tenant ID: '" + tenantId + "' (must match [a-z0-9][a-z0-9-]{0,62})");
                }
                Tenant tenant = entry.getValue() == null
                        ? new Tenant(null, List.of(), null)
                        : entry.getValue();
                normalized.put(tenantId, tenant);
            }
            tenants = Collections.unmodifiableMap(normalized);
        }

        if (enabled && tenants.isEmpty()) {
            throw new IllegalArgumentException(
                    "vetogate.tenancy.tenants must not be empty when vetogate.tenancy.enabled=true");
        }
    }

    /** Returns a disabled tenancy configuration suitable for single-tenant defaults and unit tests. */
    public static TenancyProperties disabled() {
        return new TenancyProperties(false, DEFAULT_CLAIM, Map.of());
    }

    /** Returns {@code true} if {@code tenantId} is declared in {@link #tenants()}. */
    @Override
    public boolean isKnownTenant(String tenantId) {
        return tenantId != null && tenants.containsKey(tenantId);
    }

    /** Looks up a configured tenant by ID. */
    public Optional<Tenant> tenant(String tenantId) {
        return tenantId == null ? Optional.empty() : Optional.ofNullable(tenants.get(tenantId));
    }

    /**
     * Returns {@code true} if the given upstream is permitted for {@code tenantId}.
     * When tenancy is disabled, all upstreams are allowed.
     */
    public boolean allowsUpstream(String tenantId, String upstream) {
        if (!enabled) {
            return true;
        }
        return tenant(tenantId).map(t -> t.allowsUpstream(upstream)).orElse(false);
    }

    /**
     * Resolves the effective budget limits for {@code tenantId}, merging any tenant overrides on top
     * of the global limits.
     */
    @Override
    public BudgetProperties.Limits resolveLimits(String tenantId, BudgetProperties.Limits globalLimits) {
        Objects.requireNonNull(globalLimits, "globalLimits");
        if (!enabled || tenantId == null) {
            return globalLimits;
        }
        Tenant tenant = tenants.get(tenantId);
        if (tenant == null || tenant.budget() == null) {
            return globalLimits;
        }
        return tenant.budget().resolve(globalLimits);
    }

    /**
     * Verifies that every upstream referenced by any tenant exists in {@code configuredUpstreams}.
     *
     * @throws IllegalArgumentException if any tenant references an unknown upstream name
     */
    public void validateUpstreams(Set<String> configuredUpstreams) {
        Objects.requireNonNull(configuredUpstreams, "configuredUpstreams");
        for (Map.Entry<String, Tenant> entry : tenants.entrySet()) {
            String tenantId = entry.getKey();
            for (String upstream : entry.getValue().upstreams()) {
                if (!configuredUpstreams.contains(upstream)) {
                    throw new IllegalArgumentException(
                            "Tenant '" + tenantId + "' references unknown upstream '" + upstream + "'");
                }
            }
        }
    }

    /**
     * Configuration for a single tenant.
     *
     * @param policyLocation optional Spring {@code Resource} location of a tenant-specific YAML policy;
     *                       when absent, the global policy ({@code vetogate.policy.*}) applies
     * @param upstreams      names from {@code vetogate.upstreams} this tenant may access (empty = none)
     * @param budget         optional per-scope budget overrides applied on top of global budget limits
     */
    public record Tenant(
            String policyLocation,
            List<String> upstreams,
            BudgetOverride budget) {

        public Tenant {
            if (policyLocation != null) {
                policyLocation = policyLocation.trim();
                if (policyLocation.isEmpty()) {
                    policyLocation = null;
                }
            }
            if (upstreams == null || upstreams.isEmpty()) {
                upstreams = List.of();
            }
            else {
                Set<String> deduplicated = new LinkedHashSet<>();
                for (String upstream : upstreams) {
                    if (upstream == null || upstream.isBlank()) {
                        throw new IllegalArgumentException(
                                "vetogate.tenancy.tenants.*.upstreams entries must not be blank");
                    }
                    deduplicated.add(upstream.trim());
                }
                upstreams = List.copyOf(deduplicated);
            }
        }

        /** Returns {@code true} if this tenant is permitted to access {@code upstream}. */
        public boolean allowsUpstream(String upstream) {
            return upstream != null && upstreams.contains(upstream);
        }
    }

    /**
     * Optional per-scope budget overrides for a tenant. Any {@code null} scope inherits the global limit.
     *
     * @param session optional session-scope limits override
     * @param agent   optional agent-scope limits override
     * @param user    optional user-scope limits override
     */
    public record BudgetOverride(
            BudgetProperties.ScopeLimits session,
            BudgetProperties.ScopeLimits agent,
            BudgetProperties.ScopeLimits user) {

        /** Merges non-null tenant scope overrides on top of the global {@link BudgetProperties.Limits}. */
        public BudgetProperties.Limits resolve(BudgetProperties.Limits global) {
            Objects.requireNonNull(global, "global");
            return new BudgetProperties.Limits(
                    session != null ? session : global.session(),
                    agent != null ? agent : global.agent(),
                    user != null ? user : global.user());
        }
    }
}
