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
 * Human approval management API ({@code /api/approvals}).
 * <p>
 * All endpoints require the {@code SCOPE_vetogate:approve} authority. The approver identity
 * is taken from the verified JWT's {@code sub} claim.
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvals;

    public ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    /** Lists approval records (newest first, up to 100); optional {@code status} filter. */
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
            throw new InvalidApprovalRequestException("Invalid status filter: " + status);
        }
        return approvals.list(parsed);
    }

    /** Returns a single approval record along with its arguments. */
    @GetMapping("/{id}")
    public Approval get(@PathVariable UUID id) {
        return approvals.findById(id);
    }

    /** Approves a {@code PENDING} record; a reason is optional. */
    @PostMapping("/{id}/approve")
    public Approval approve(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        String reason = body == null ? null : body.reason();
        return approvals.approve(id, jwt.getSubject(), reason);
    }

    /** Rejects a {@code PENDING} record; a reason is required. */
    @PostMapping("/{id}/reject")
    public Approval reject(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        String reason = body == null ? null : body.reason();
        return approvals.reject(id, jwt.getSubject(), reason);
    }

    /** Request body for an approval or rejection decision. */
    public record DecisionRequest(String reason) {
    }
}
