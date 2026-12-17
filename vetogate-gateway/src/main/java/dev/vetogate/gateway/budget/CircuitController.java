package dev.vetogate.gateway.budget;

import java.util.List;

import dev.vetogate.gateway.audit.AuditEntry;
import dev.vetogate.gateway.audit.AuditEventTypes;
import dev.vetogate.gateway.audit.AuditLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Döngü kesici devre yönetim API'si ({@code /api/circuits}).
 * <p>
 * Tüm uç noktalar {@code SCOPE_vetogate:admin} yetkisi gerektirir.
 */
@RestController
@RequestMapping("/api/circuits")
public class CircuitController {

    private static final Logger log = LoggerFactory.getLogger(CircuitController.class);

    private final BudgetService budgetService;

    private final AuditLog auditLog;

    public CircuitController(BudgetService budgetService, AuditLog auditLog) {
        this.budgetService = budgetService;
        this.auditLog = auditLog;
    }

    /** Açık devreleri listeler; süresi dolmuş kayıtları kümeden temizler. */
    @GetMapping
    public List<OpenCircuit> list() {
        return budgetService.listOpenCircuits();
    }

    /** Açık devreyi ve ilişkili döngü sayaçlarını sıfırlar. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        String actor = jwt == null ? "unknown" : jwt.getSubject();
        budgetService.resetCircuit(id, actor);
        try {
            auditLog.append(AuditEntry.builder(AuditEventTypes.CIRCUIT_RESET)
                    .actor(actor)
                    .detail("circuit_id", id)
                    .build());
        }
        catch (RuntimeException e) {
            log.error("Failed to write circuit.reset audit record for circuit {}: {}", id, e.toString(), e);
        }
    }
}
