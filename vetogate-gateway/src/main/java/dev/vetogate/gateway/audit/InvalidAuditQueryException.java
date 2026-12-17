package dev.vetogate.gateway.audit;

/** Thrown when an audit REST API query parameter is invalid (mapped to HTTP 400 ProblemDetail). */
public class InvalidAuditQueryException extends RuntimeException {

    public InvalidAuditQueryException(String message) {
        super(message);
    }
}
