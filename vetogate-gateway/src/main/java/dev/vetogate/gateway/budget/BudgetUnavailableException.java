package dev.vetogate.gateway.budget;

/** Thrown to return HTTP 503 on management endpoints when Redis is unreachable. */
public class BudgetUnavailableException extends RuntimeException {

    public BudgetUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
