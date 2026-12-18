package dev.vetogate.gateway.security;

/**
 * Tenant claim settings that the security layer needs to resolve and validate a caller's tenant.
 * <p>
 * Implemented by {@code TenancyProperties}; defined here so the security layer does not depend on
 * the tenancy package.
 */
public interface TenantClaims {

    /** Returns {@code true} when multi-tenant isolation is enabled. */
    boolean enabled();

    /** Returns the JWT claim name carrying the tenant identifier. */
    String claim();

    /** Returns {@code true} if {@code tenantId} is a declared tenant. */
    boolean isKnownTenant(String tenantId);

    /** Returns settings with tenancy disabled. */
    static TenantClaims disabled() {
        return new TenantClaims() {
            @Override
            public boolean enabled() {
                return false;
            }

            @Override
            public String claim() {
                return "tenant";
            }

            @Override
            public boolean isKnownTenant(String tenantId) {
                return false;
            }
        };
    }
}
