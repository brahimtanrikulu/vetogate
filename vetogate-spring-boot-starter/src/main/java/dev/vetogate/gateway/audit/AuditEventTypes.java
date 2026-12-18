package dev.vetogate.gateway.audit;

import java.util.Set;

/** Known audit event types written to {@code audit_events.event_type}. */
public final class AuditEventTypes {

    public static final String TOOL_CALL_DENIED = "tool_call.denied";

    public static final String TOOL_CALL_REJECTED = "tool_call.rejected";

    public static final String TOOL_CALL_FORWARDED = "tool_call.forwarded";

    public static final String TOOL_CALL_COMPLETED = "tool_call.completed";

    public static final String APPROVAL_REQUESTED = "approval.requested";

    public static final String APPROVAL_APPROVED = "approval.approved";

    public static final String APPROVAL_REJECTED = "approval.rejected";

    public static final String APPROVAL_EXPIRED = "approval.expired";

    public static final String APPROVAL_EXECUTED = "approval.executed";

    public static final String APPROVAL_EXECUTION_UNKNOWN = "approval.execution_unknown";

    public static final String CIRCUIT_RESET = "circuit.reset";

    public static final String BUDGET_REDIS_FAILURE_ALLOWED = "budget.redis_failure_allowed";

    public static final Set<String> ALL = Set.of(
            TOOL_CALL_DENIED,
            TOOL_CALL_REJECTED,
            TOOL_CALL_FORWARDED,
            TOOL_CALL_COMPLETED,
            APPROVAL_REQUESTED,
            APPROVAL_APPROVED,
            APPROVAL_REJECTED,
            APPROVAL_EXPIRED,
            APPROVAL_EXECUTED,
            APPROVAL_EXECUTION_UNKNOWN,
            CIRCUIT_RESET,
            BUDGET_REDIS_FAILURE_ALLOWED);

    private AuditEventTypes() {
    }

    /** Returns {@code true} if {@code eventType} is one of the recognized audit event types. */
    public static boolean isKnown(String eventType) {
        return eventType != null && ALL.contains(eventType);
    }
}
