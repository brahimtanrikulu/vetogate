package dev.vetogate.gateway.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Required settings for safe gateway operation. The application fails to start if any is missing.
 * <p>
 * {@code request-state-secret}: key used to sign MRTR {@code requestState} values.
 * If omitted, Spring AI generates a random key per process, breaking in-flight multi-turn
 * requests across restarts and multiple instances.
 */
@Component
public class RequiredSettings {

    static final String REQUEST_STATE_SECRET = "spring.ai.mcp.server.modern.request-state-secret";

    static final String DEV_LOGIN = "vetogate.security.dev-login";

    static final String DEV_HMAC_SECRET = "vetogate.security.dev-hmac-secret";

    public RequiredSettings(Environment environment) {
        String secret = environment.getProperty(REQUEST_STATE_SECRET);
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(REQUEST_STATE_SECRET
                    + " is required (at least 32 bytes). Set the VETOGATE_REQUEST_STATE_SECRET environment variable"
                    + " or run locally with the 'dev' profile.");
        }
        boolean devLogin = Boolean.parseBoolean(environment.getProperty(DEV_LOGIN, "false"));
        String devSecret = environment.getProperty(DEV_HMAC_SECRET);
        if (devLogin && (devSecret == null || devSecret.isBlank())) {
            throw new IllegalStateException(DEV_HMAC_SECRET + " cannot be blank when " + DEV_LOGIN
                    + "=true. Provide a dev-hmac-secret of at least 32 bytes for dev login"
                    + " or disable dev-login.");
        }
    }
}
