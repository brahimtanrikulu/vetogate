package dev.vetogate.gateway.budget;

/** Thrown when a malformed circuit ID is supplied (HTTP 400). */
public class InvalidCircuitIdException extends RuntimeException {

    public InvalidCircuitIdException(String message) {
        super(message);
    }
}
