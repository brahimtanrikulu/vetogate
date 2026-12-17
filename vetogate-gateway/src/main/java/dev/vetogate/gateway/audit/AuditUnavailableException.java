package dev.vetogate.gateway.audit;

/** Thrown when a required fail-closed audit record cannot be persisted. */
public class AuditUnavailableException extends RuntimeException {

    public AuditUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
