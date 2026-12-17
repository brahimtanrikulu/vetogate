package dev.vetogate.gateway.approval;

/** Invalid state transition, expired record, or version conflict (HTTP 409). */
public class ApprovalConflictException extends RuntimeException {

    public ApprovalConflictException(String message) {
        super(message);
    }
}
