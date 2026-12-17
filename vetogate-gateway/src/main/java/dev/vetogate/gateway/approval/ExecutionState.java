package dev.vetogate.gateway.approval;

/** Upstream execution state of an approved call (for idempotent single execution). */
public enum ExecutionState {
    NOT_STARTED,
    RUNNING,
    DONE
}
