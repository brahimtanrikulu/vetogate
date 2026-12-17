package dev.vetogate.gateway.approval;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * İnsan onayı yönetim API'si ({@code /api/approvals}).
 * <p>
 * Tüm uç noktalar {@code SCOPE_vetogate:approve} yetkisi gerektirir. Onaylayan kimliği
 * doğrulanmış JWT'nin {@code sub} claim'inden alınır.
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvals;

    public ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    /** Onay kayıtlarını listeler (en yeni önce, en çok 100); isteğe bağlı {@code status} filtresi. */
    @GetMapping
    public List<Approval> list(@RequestParam(required = false) String status) {
        if (status == null || status.isBlank()) {
            return approvals.list(null);
        }
        ApprovalStatus parsed;
        try {
            parsed = ApprovalStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException e) {
            throw new InvalidApprovalRequestException("Geçersiz durum filtresi: " + status);
        }
        return approvals.list(parsed);
    }

    /** Tek onay kaydını argümanlarıyla birlikte döner. */
    @GetMapping("/{id}")
    public Approval get(@PathVariable UUID id) {
        return approvals.findById(id);
    }

    /** {@code PENDING} durumundaki kaydı onaylar; gerekçe isteğe bağlıdır. */
    @PostMapping("/{id}/approve")
    public Approval approve(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        String reason = body == null ? null : body.reason();
        return approvals.approve(id, jwt.getSubject(), reason);
    }

    /** {@code PENDING} durumundaki kaydı reddeder; gerekçe zorunludur. */
    @PostMapping("/{id}/reject")
    public Approval reject(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        String reason = body == null ? null : body.reason();
        return approvals.reject(id, jwt.getSubject(), reason);
    }

    /** Onay ya da ret isteğinin gövdesi. */
    public record DecisionRequest(String reason) {
    }
}
