package dev.vetogate.gateway.budget;

/** Redis'e erişilemediğinde bütçe kontrolünün davranışı ({@code vetogate.budget.on-redis-failure}). */
public enum RedisFailureMode {
    /** Varsayılan (fail-closed): çağrı reddedilir. */
    DENY,
    /** Fail-open: uyarı loglanarak çağrıya izin verilir. */
    ALLOW
}
