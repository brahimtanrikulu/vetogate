package dev.vetogate.gateway.approval;

/** Eksik red gerekçesi ya da geçersiz sorgu parametresi (HTTP 400). */
public class InvalidApprovalRequestException extends RuntimeException {

    public InvalidApprovalRequestException(String message) {
        super(message);
    }
}
