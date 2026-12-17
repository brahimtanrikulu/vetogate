package dev.vetogate.gateway.budget;

import java.util.List;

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

    private final BudgetService budgetService;

    public CircuitController(BudgetService budgetService) {
        this.budgetService = budgetService;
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
        String actor = jwt == null ? "bilinmiyor" : jwt.getSubject();
        budgetService.resetCircuit(id, actor);
    }
}
