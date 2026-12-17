package dev.vetogate.gateway.approval;

import java.util.UUID;

/** İstenen onay kaydı veritabanında bulunamadığında fırlatılır (HTTP 404). */
public class ApprovalNotFoundException extends RuntimeException {

    public ApprovalNotFoundException(UUID id) {
        super("Onay kaydı bulunamadı: " + id);
    }
}
