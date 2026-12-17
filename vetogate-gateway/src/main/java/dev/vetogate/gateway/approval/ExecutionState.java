package dev.vetogate.gateway.approval;

/** Onaylanmış bir çağrının upstream yürütme durumu (idempotent tek yürütme için). */
public enum ExecutionState {
    NOT_STARTED,
    RUNNING,
    DONE
}
