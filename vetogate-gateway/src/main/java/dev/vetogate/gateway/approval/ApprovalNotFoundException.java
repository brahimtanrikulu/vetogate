package dev.vetogate.gateway.approval;

import java.util.UUID;

/** Thrown when the requested approval record is not found in the database (HTTP 404). */
public class ApprovalNotFoundException extends RuntimeException {

    public ApprovalNotFoundException(UUID id) {
        super("Approval not found: " + id);
    }
}
