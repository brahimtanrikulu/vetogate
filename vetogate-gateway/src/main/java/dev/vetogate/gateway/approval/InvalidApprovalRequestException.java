package dev.vetogate.gateway.approval;

/** Missing rejection reason or invalid query parameter (HTTP 400). */
public class InvalidApprovalRequestException extends RuntimeException {

    public InvalidApprovalRequestException(String message) {
        super(message);
    }
}
