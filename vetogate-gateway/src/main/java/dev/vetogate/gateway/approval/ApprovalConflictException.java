package dev.vetogate.gateway.approval;

/** Geçersiz durum geçişi, süresi dolmuş kayıt ya da sürüm çakışması (HTTP 409). */
public class ApprovalConflictException extends RuntimeException {

    public ApprovalConflictException(String message) {
        super(message);
    }
}
