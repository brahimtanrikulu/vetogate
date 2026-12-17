package dev.vetogate.gateway.budget;

/** Budget check behavior when Redis is unreachable ({@code vetogate.budget.on-redis-failure}). */
public enum RedisFailureMode {
    /** Default (fail-closed): calls are denied. */
    DENY,
    /** Fail-open: calls are allowed with a warning logged. */
    ALLOW
}
