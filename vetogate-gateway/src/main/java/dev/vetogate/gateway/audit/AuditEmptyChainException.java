package dev.vetogate.gateway.audit;

/** Thrown when a checkpoint is requested while the audit chain is empty (mapped to HTTP 404 ProblemDetail). */
public class AuditEmptyChainException extends RuntimeException {

    public AuditEmptyChainException(String message) {
        super(message);
    }
}
