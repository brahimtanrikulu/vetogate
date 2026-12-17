package dev.vetogate.gateway.budget;

/** Thrown when the requested circuit ID is not found among open circuits (HTTP 404). */
public class CircuitNotFoundException extends RuntimeException {

    public CircuitNotFoundException(String id) {
        super("Open circuit not found: " + id);
    }
}
