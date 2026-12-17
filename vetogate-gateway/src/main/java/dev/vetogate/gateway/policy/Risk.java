package dev.vetogate.gateway.policy;

import java.util.Objects;

/**
 * Risk level of a tool call.
 * <ul>
 * <li>{@link #LOW}: forwarded directly.</li>
 * <li>{@link #MEDIUM}: forwarded with a warning log entry.</li>
 * <li>{@link #HIGH}: requires human approval (fail-closed deny if approval flow is unavailable).</li>
 * </ul>
 */
public enum Risk {
    LOW,
    MEDIUM,
    HIGH;

    /** Returns the higher of the two risk levels. */
    public static Risk max(Risk a, Risk b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
