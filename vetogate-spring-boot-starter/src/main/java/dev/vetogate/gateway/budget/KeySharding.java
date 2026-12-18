package dev.vetogate.gateway.budget;

/**
 * How budget counter keys are spread over Redis Cluster hash slots ({@code vetogate.budget.key-sharding}).
 * <p>
 * The loop breaker always uses one hash slot per circuit; this setting only affects the
 * session, agent and user budget counters.
 */
public enum KeySharding {

    /**
     * Default: all budget counters of one tenant share a single hash tag, so one Lua call checks
     * every scope first and consumes all of them only when none rejects. A rejected call never
     * touches any counter. In single-tenant mode every budget counter lives in one slot.
     */
    TENANT,

    /**
     * Each scope (one session, one agent, one user) gets its own hash tag. Load spreads over more
     * slots, but scopes are checked in separate Lua calls: when a later scope rejects, the earlier
     * scopes are rolled back, and concurrent calls can briefly see that consumption.
     */
    SCOPE
}
