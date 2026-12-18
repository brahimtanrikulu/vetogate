package dev.vetogate.gateway.audit;

/** Behavior when a required "before" audit record cannot be persisted ({@code vetogate.audit.on-failure}). */
public enum AuditFailureMode {
    /** Default (fail-closed): reject the tool call when a required audit record cannot be written. */
    DENY,
    /** Fail-open: log an error and allow the tool call to proceed. */
    ALLOW
}
