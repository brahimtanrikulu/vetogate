package dev.vetogate.gateway.ui;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Yalnız {@code vetogate.security.dev-login=true} ve {@code vetogate.security.dev-hmac-secret}
 * dolu olduğunda eşleşen Spring koşulu.
 */
final class DevLoginEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment env = context.getEnvironment();
        boolean devLogin = Boolean.parseBoolean(env.getProperty("vetogate.security.dev-login", "false"));
        String secret = env.getProperty("vetogate.security.dev-hmac-secret");
        return devLogin && secret != null && !secret.isBlank();
    }
}
