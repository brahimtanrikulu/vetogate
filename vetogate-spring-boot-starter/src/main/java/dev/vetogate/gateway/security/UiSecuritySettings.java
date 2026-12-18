package dev.vetogate.gateway.security;

/**
 * Approval UI settings that the security layer needs to build the UI Content-Security-Policy.
 * <p>
 * Implemented by {@code UiProperties}; defined here so the security layer does not depend on the
 * ui package.
 */
public interface UiSecuritySettings {

    /** Returns {@code true} when OIDC sign-in is configured for the approval UI. */
    boolean oidcEnabled();

    /** Returns the OIDC issuer origin ({@code scheme://host[:port]}), or {@code null} when OIDC is off. */
    String oidcIssuerOrigin();
}
