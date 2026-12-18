package dev.vetogate.gateway.ui;

import java.net.URI;
import java.util.Locale;

import dev.vetogate.gateway.security.UiSecuritySettings;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Approval UI settings ({@code vetogate.ui}).
 * <p>
 * When {@link Oidc} is configured, the approval UI enables OAuth 2.0 Authorization Code + PKCE
 * sign-in against the specified OIDC issuer and extends the UI's {@code Content-Security-Policy}
 * {@code connect-src} directive with the issuer's origin.
 *
 * @param oidc optional OIDC sign-in settings for the approval UI
 */
@ConfigurationProperties("vetogate.ui")
public record UiProperties(@DefaultValue Oidc oidc) implements UiSecuritySettings {

    public UiProperties {
        oidc = oidc == null ? new Oidc(null, null, Oidc.DEFAULT_SCOPE) : oidc;
    }

    /** Returns {@code true} when OIDC sign-in is configured for the approval UI. */
    @Override
    public boolean oidcEnabled() {
        return oidc != null && oidc.issuer() != null && !oidc.issuer().isBlank();
    }

    /**
     * Returns the OIDC issuer origin ({@code scheme://host[:port]}) when OIDC is enabled,
     * or {@code null} when OIDC is disabled.
     */
    @Override
    public String oidcIssuerOrigin() {
        return oidcEnabled() ? oidc.origin() : null;
    }

    /**
     * OIDC public-client settings for the approval UI ({@code vetogate.ui.oidc}).
     *
     * @param issuer   OIDC issuer base URL ({@code http} or {@code https}, without query or fragment)
     * @param clientId OAuth 2.0 public client ID registered at the issuer
     * @param scope    space-separated OAuth 2.0 scopes requested during sign-in
     */
    public record Oidc(
            String issuer,
            String clientId,
            @DefaultValue(DEFAULT_SCOPE) String scope) {

        /** Default OAuth 2.0 scopes requested by the approval UI. */
        public static final String DEFAULT_SCOPE = "openid vetogate:approve vetogate:audit";

        public Oidc {
            boolean hasIssuer = issuer != null && !issuer.isBlank();
            boolean hasClientId = clientId != null && !clientId.isBlank();
            if (hasIssuer && !hasClientId) {
                throw new IllegalArgumentException(
                        "vetogate.ui.oidc.client-id must be set when vetogate.ui.oidc.issuer is configured");
            }
            if (!hasIssuer && hasClientId) {
                throw new IllegalArgumentException(
                        "vetogate.ui.oidc.issuer must be set when vetogate.ui.oidc.client-id is configured");
            }
            if (hasIssuer) {
                issuer = issuer.trim();
                clientId = clientId.trim();
                validateIssuer(issuer);
            }
            else {
                issuer = null;
                clientId = null;
            }
            scope = (scope == null || scope.isBlank()) ? DEFAULT_SCOPE : scope.trim();
        }

        /** Returns the configured issuer without any trailing slash, or {@code null} when unset. */
        public String normalizedIssuer() {
            if (issuer == null) {
                return null;
            }
            String value = issuer;
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
            return value;
        }

        /** Returns the issuer origin ({@code scheme://host[:port]}), or {@code null} when unset. */
        public String origin() {
            if (issuer == null) {
                return null;
            }
            URI uri = URI.create(issuer);
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            int port = uri.getPort();
            return port != -1 ? scheme + "://" + host + ":" + port : scheme + "://" + host;
        }

        private static void validateIssuer(String value) {
            URI uri;
            try {
                uri = URI.create(value);
            }
            catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "vetogate.ui.oidc.issuer must be a valid absolute http or https URL: " + value, e);
            }
            String scheme = uri.getScheme();
            if (!uri.isAbsolute()
                    || uri.isOpaque()
                    || scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw new IllegalArgumentException(
                        "vetogate.ui.oidc.issuer must be an absolute http or https URL with a host: " + value);
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException(
                        "vetogate.ui.oidc.issuer must not contain a query string or fragment: " + value);
            }
        }
    }
}
