package dev.vetogate.gateway.approval;

/**
 * Upstream execution state of an approved call (for idempotent single execution).
 * <p>
 * {@link #UNKNOWN} marks an execution that remained {@link #RUNNING} past
 * {@code vetogate.approval.stuck-execution-timeout} (for example, after a gateway crash);
 * it is never retried automatically and must be reconciled by a human.
 */
public enum ExecutionState {
    NOT_STARTED,
    RUNNING,
    DONE,
    UNKNOWN
}
