package dev.vetogate.gateway.approval;

import java.util.Objects;

import dev.vetogate.gateway.audit.AuditEntry;

/**
 * Builds audit entries for approval lifecycle events.
 * <p>
 * Lives in the approval package so the audit package does not depend on {@link Approval}.
 */
public final class ApprovalAuditEntries {

    private ApprovalAuditEntries() {
    }

    /** Creates a builder pre-populated with identity and policy fields from an {@link Approval}. */
    public static AuditEntry.Builder from(String eventType, Approval approval) {
        Objects.requireNonNull(approval, "approval");
        AuditEntry.Builder builder = AuditEntry.builder(eventType)
                .agentId(approval.agentId())
                .onBehalfOf(approval.onBehalfOf())
                .sessionId(approval.sessionId())
                .correlationId(approval.correlationId())
                .tool(approval.tool())
                .ruleId(approval.ruleId())
                .policyVersion(approval.policyVersion())
                .approvalId(approval.id());
        if (approval.tenantId() != null) {
            builder.detail("tenant", approval.tenantId());
        }
        return builder;
    }
}
