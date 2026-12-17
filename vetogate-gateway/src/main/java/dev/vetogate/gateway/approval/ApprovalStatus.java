package dev.vetogate.gateway.approval;

/** Bir insan onayı kaydının yaşam döngüsü durumu. */
public enum ApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXPIRED
}
