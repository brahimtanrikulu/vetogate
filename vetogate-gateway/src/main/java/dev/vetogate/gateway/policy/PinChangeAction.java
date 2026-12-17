package dev.vetogate.gateway.policy;

/** Action taken on a schema pin mismatch ({@code vetogate.policy.on-pin-change}). */
public enum PinChangeAction {
    /** Changed tool is removed from the catalog; it cannot be listed or invoked. */
    BLOCK,
    /** Changed tool remains in the catalog with a {@link Risk#HIGH} pin risk floor. */
    HIGH
}
