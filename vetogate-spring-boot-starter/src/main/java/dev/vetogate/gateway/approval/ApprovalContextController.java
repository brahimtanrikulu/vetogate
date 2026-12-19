package dev.vetogate.gateway.approval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import dev.vetogate.gateway.audit.AuditEvent;
import dev.vetogate.gateway.audit.AuditEventTypes;
import dev.vetogate.gateway.audit.AuditLog;
import dev.vetogate.gateway.policy.PolicyDecider;
import dev.vetogate.gateway.security.CallerContext;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What an approver needs besides the approval record itself ({@code /api/approvals}).
 * <p>
 * Requires the same {@code SCOPE_vetogate:approve} authority as the rest of {@code /api/approvals}.
 * Approvers usually lack the audit scope, so the earlier calls of the session are returned here in a
 * reduced form: tool name, time and outcome only, never arguments or results.
 */
@RestController
@RequestMapping("/api/approvals")
public class ApprovalContextController {

    /** Maximum number of earlier calls returned for one approval. */
    static final int MAX_EARLIER_CALLS = 20;

    private static final Map<String, EarlierCallOutcome> OUTCOMES = Map.of(
            AuditEventTypes.TOOL_CALL_FORWARDED, EarlierCallOutcome.RAN,
            AuditEventTypes.TOOL_CALL_DENIED, EarlierCallOutcome.BLOCKED,
            AuditEventTypes.TOOL_CALL_REJECTED, EarlierCallOutcome.STOPPED,
            AuditEventTypes.APPROVAL_REQUESTED, EarlierCallOutcome.APPROVAL_REQUESTED);

    private final ApprovalService approvals;

    private final AuditLog audit;

    private final ObjectProvider<PolicyDecider> policy;

    private final ApprovalDisplayProperties display;

    public ApprovalContextController(
            ApprovalService approvals,
            AuditLog audit,
            ObjectProvider<PolicyDecider> policy,
            ApprovalDisplayProperties display) {
        this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.display = Objects.requireNonNull(display, "display");
    }

    /** Returns how tools and agents are presented to approvers. */
    @GetMapping("/display")
    public ApprovalDisplayProperties display() {
        return display;
    }

    /** Returns the rule description and the earlier calls of the same session. */
    @GetMapping("/{id}/context")
    public ApprovalContext context(
            @PathVariable UUID id,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String tenantId = caller == null ? null : caller.tenantId();
        Approval approval = approvals.findById(id, tenantId);
        String ruleDescription = ruleDescription(approval);
        List<EarlierCall> earlierCalls = earlierCalls(approval);
        boolean untrusted = earlierCalls.stream().anyMatch(EarlierCall::untrustedContent);
        return new ApprovalContext(ruleDescription, earlierCalls, untrusted);
    }

    private String ruleDescription(Approval approval) {
        if (approval.ruleId() == null) {
            return null;
        }
        PolicyDecider decider = policy.getIfAvailable();
        if (decider == null) {
            return null;
        }
        return decider.ruleDescription(approval.tenantId(), approval.ruleId()).orElse(null);
    }

    private List<EarlierCall> earlierCalls(Approval approval) {
        List<AuditEvent> events = audit.sessionActivity(
                approval.sessionId(),
                approval.tenantId(),
                approval.createdAt(),
                Set.copyOf(OUTCOMES.keySet()),
                MAX_EARLIER_CALLS + 1);
        List<EarlierCall> calls = new ArrayList<>();
        for (AuditEvent event : events) {
            if (event.tool() == null
                    || Objects.equals(event.correlationId(), approval.correlationId())
                    || Objects.equals(event.approvalId(), approval.id())) {
                continue;
            }
            calls.add(new EarlierCall(
                    event.tool(),
                    event.occurredAt(),
                    OUTCOMES.get(event.eventType()),
                    display.isUntrustedContent(event.tool())));
            if (calls.size() == MAX_EARLIER_CALLS) {
                break;
            }
        }
        return calls.reversed();
    }

    /**
     * Context shown next to an approval.
     *
     * @param ruleDescription  description of the policy rule that asked for approval, if known
     * @param earlierCalls     earlier calls of the same session, oldest first (at most 20)
     * @param untrustedContent whether any earlier call read content that may carry outside text
     */
    public record ApprovalContext(
            String ruleDescription,
            List<EarlierCall> earlierCalls,
            boolean untrustedContent) {
    }

    /**
     * One earlier call of the same session.
     *
     * @param tool             catalog tool name
     * @param occurredAt       when the gateway recorded it
     * @param outcome          what happened to it
     * @param untrustedContent whether the tool may return outside text (from display settings)
     */
    public record EarlierCall(String tool, Instant occurredAt, EarlierCallOutcome outcome, boolean untrustedContent) {
    }

    /** What happened to an earlier call. */
    public enum EarlierCallOutcome {
        /** Allowed and sent to the upstream. */
        RAN,
        /** Denied by policy. */
        BLOCKED,
        /** Stopped by a budget, rate limit or loop breaker. */
        STOPPED,
        /** Held for human approval. */
        APPROVAL_REQUESTED
    }
}
