package dev.vetogate.gateway.approval;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import dev.vetogate.gateway.pii.PiiMasker;
import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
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

    private final PiiMasker piiMasker;

    @Autowired
    public ApprovalController(ApprovalService approvals, PiiMasker piiMasker) {
        this.approvals = approvals;
        this.piiMasker = Objects.requireNonNull(piiMasker, "piiMasker");
    }

    public ApprovalController(ApprovalService approvals) {
        this(approvals, PiiMasker.disabled());
    }

    /** Lists approval records (newest first, up to 100); optional {@code status} filter. */
    @GetMapping
    public List<Approval> list(
            @RequestParam(required = false) String status,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String tenantId = caller == null ? null : caller.tenantId();
        if (status == null || status.isBlank()) {
            return approvals.list(null, tenantId).stream().map(this::maskForView).toList();
        }
        ApprovalStatus parsed;
        try {
            parsed = ApprovalStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException e) {
            throw new InvalidApprovalRequestException("Invalid status filter: " + status);
        }
        return approvals.list(parsed, tenantId).stream().map(this::maskForView).toList();
    }

    /** Returns a single approval record along with its arguments. */
    @GetMapping("/{id}")
    public Approval get(
            @PathVariable UUID id,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String tenantId = caller == null ? null : caller.tenantId();
        return maskForView(approvals.findById(id, tenantId));
    }

    /** Approves a {@code PENDING} record; a reason is optional. */
    @PostMapping("/{id}/approve")
    public Approval approve(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String reason = body == null ? null : body.reason();
        String tenantId = caller == null ? null : caller.tenantId();
        return maskForView(approvals.approve(id, jwt.getSubject(), reason, tenantId));
    }

    /** Rejects a {@code PENDING} record; a reason is required. */
    @PostMapping("/{id}/reject")
    public Approval reject(
            @PathVariable UUID id,
            @RequestBody(required = false) DecisionRequest body,
            @AuthenticationPrincipal Jwt jwt,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String reason = body == null ? null : body.reason();
        String tenantId = caller == null ? null : caller.tenantId();
        return maskForView(approvals.reject(id, jwt.getSubject(), reason, tenantId));
    }

    private Approval maskForView(Approval approval) {
        if (approval == null || !piiMasker.appliesTo(approval.tool())) {
            return approval;
        }
        Map<String, Object> maskedArgs = piiMasker.maskArguments(approval.arguments());
        McpSchema.CallToolResult maskedResult = approval.result() == null
                ? null
                : piiMasker.mask(approval.result());
        return new Approval(
                approval.id(),
                approval.tool(),
                approval.upstream(),
                approval.upstreamTool(),
                maskedArgs,
                approval.agentId(),
                approval.onBehalfOf(),
                approval.sessionId(),
                approval.correlationId(),
                approval.policyVersion(),
                approval.ruleId(),
                approval.status(),
                approval.createdAt(),
                approval.expiresAt(),
                approval.decidedAt(),
                approval.decidedBy(),
                approval.decisionReason(),
                approval.execution(),
                maskedResult,
                approval.executedAt(),
                approval.version(),
                approval.tenantId());
    }

    /** Request body for an approval or rejection decision. */
    public record DecisionRequest(String reason) {
    }
}
