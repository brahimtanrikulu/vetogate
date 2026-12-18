package dev.vetogate.gateway.approval;

/** Separation of duties violation: the requesting agent or user cannot decide their own request (HTTP 403). */
public class SeparationOfDutiesException extends RuntimeException {

    public SeparationOfDutiesException(String message) {
        super(message);
    }
}
