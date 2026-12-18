package dev.vetogate.gateway.budget;

/**
 * Call-limit time window algorithm ({@code vetogate.budget.window-mode}).
 * <p>
 * Applies to call limits; token and duration limits always use fixed windows.
 */
public enum WindowMode {
    /** Default: fixed tumbling window aligned to {@code floor(now / window)}. */
    FIXED,
    /**
     * Sliding-window counter: estimates calls over the trailing window as
     * {@code prev * (1 - elapsed / window) + current}, preventing bursts straddling window boundaries.
     */
    SLIDING
}
