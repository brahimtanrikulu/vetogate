package dev.vetogate.gateway.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Agent identity settings ({@code vetogate.security}).
 * <p>
 * In production, JWT validation uses Spring Boot's standard properties
 * ({@code spring.security.oauth2.resourceserver.jwt.issuer-uri} or {@code jwk-set-uri}).
 * {@code dev-hmac-secret} and {@code dev-login} are for local development only.
 *
 * @param claims        JWT claim names for identity fields
 * @param devHmacSecret when set, accepts locally HS256-signed tokens (at least 32 bytes)
 * @param devAudience   expected {@code aud} value in local dev tokens
 * @param devLogin      enables the {@code POST /api/dev/token} endpoint for local development only
 */
@ConfigurationProperties("vetogate.security")
public record AgentIdentityProperties(
        @DefaultValue Claims claims,
        String devHmacSecret,
        @DefaultValue("vetogate") String devAudience,
        @DefaultValue("false") boolean devLogin) {

    public AgentIdentityProperties {
        if (devLogin && !hasDevHmacSecret(devHmacSecret)) {
            throw new IllegalArgumentException(
                    "vetogate.security.dev-hmac-secret cannot be blank when vetogate.security.dev-login=true");
        }
    }

    /** Returns {@code true} when local dev login is enabled and the HS256 secret is configured. */
    public boolean isDevLoginEnabled() {
        return devLogin && hasDevHmacSecret(devHmacSecret);
    }

    private static boolean hasDevHmacSecret(String secret) {
        return secret != null && !secret.isBlank();
    }

    /**
     * @param agent      agent identity; missing claim yields HTTP 401
     * @param onBehalfOf user on whose behalf the agent acts; optional
     * @param session    session ID; falls back to {@code X-Gateway-Session} header or a generated ID
     */
    public record Claims(
            @DefaultValue("sub") String agent,
            @DefaultValue("on_behalf_of") String onBehalfOf,
            @DefaultValue("sid") String session) {
    }
}
