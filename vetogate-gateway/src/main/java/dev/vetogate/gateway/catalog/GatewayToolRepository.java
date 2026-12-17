package dev.vetogate.gateway.catalog;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalService;
import dev.vetogate.gateway.approval.ApprovalStatus;
import dev.vetogate.gateway.audit.AuditEntry;
import dev.vetogate.gateway.audit.AuditEventTypes;
import dev.vetogate.gateway.audit.AuditFailureMode;
import dev.vetogate.gateway.audit.AuditLog;
import dev.vetogate.gateway.audit.AuditProperties;
import dev.vetogate.gateway.audit.AuditUnavailableException;
import dev.vetogate.gateway.budget.BudgetDecision;
import dev.vetogate.gateway.budget.BudgetService;
import dev.vetogate.gateway.common.CanonicalHash;
import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.policy.Effect;
import dev.vetogate.gateway.policy.PolicyEngine;
import dev.vetogate.gateway.policy.Risk;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

/**
 * Gateway tool catalog and single invocation entry point.
 * <p>
 * Replaces Spring AI's default in-memory repository (which is
 * {@code @ConditionalOnMissingBean}). Every {@code tools/list} and {@code tools/call}
 * arrives here with the caller's context ({@link McpRequestContext}). Unauthenticated
 * requests are rejected; visibility and invocation decisions are enforced via {@link PolicyEngine}.
 * <p>
 * High-risk ({@link Risk#HIGH}) calls are routed into the human approval workflow
 * ({@link ApprovalService}). The virtual {@value #CHECK_APPROVAL_TOOL} tool is present in
 * every authenticated agent's catalog, exempt from policy, budget, and loop checks (agents
 * poll pending approvals repeatedly; ADR-002).
 */
@Component
public class GatewayToolRepository implements McpSyncToolRepository {

    public static final String CHECK_APPROVAL_TOOL = "gateway.check_approval";

    private static final long SYNC_WAIT_POLL_MS = 250;

    private static final McpSchema.Tool CHECK_APPROVAL_DEFINITION = JsonMapper.builder().build().readValue("""
            {
              "name": "gateway.check_approval",
              "description": "Checks the status of a tool call awaiting human approval. If approved, executes the call once and returns its result.",
              "inputSchema": {
                "type": "object",
                "properties": {
                  "approval_id": { "type": "string" }
                },
                "required": ["approval_id"]
              }
            }
            """, McpSchema.Tool.class);

    private static final Logger log = LoggerFactory.getLogger(GatewayToolRepository.class);

    private final UpstreamToolCatalog catalog;

    private final UpstreamInvoker upstreamInvoker;

    private final PolicyEngine policy;

    private final ApprovalService approvals;

    private final ApprovalProperties approvalProperties;

    private final BudgetService budgetService;

    private final AuditLog auditLog;

    private final AuditProperties auditProperties;

    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyEngine policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties,
            BudgetService budgetService,
            AuditLog auditLog,
            AuditProperties auditProperties) {
        this.catalog = catalog;
        this.upstreamInvoker = upstreamInvoker;
        this.policy = policy;
        this.approvals = approvals;
        this.approvalProperties = approvalProperties;
        this.budgetService = budgetService;
        this.auditLog = auditLog;
        this.auditProperties = auditProperties;
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        CallerContext caller = CallerContext.require(context);
        List<McpSchema.Tool> visible = new ArrayList<>();
        for (McpSchema.Tool tool : catalog.all()) {
            if (policy.isVisible(caller, tool.name())) {
                visible.add(tool);
            }
        }
        visible.add(CHECK_APPROVAL_DEFINITION);
        return ToolsPage.of(visible);
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        CallerContext caller = CallerContext.require(context);
        if (CHECK_APPROVAL_TOOL.equals(name)) {
            return McpSyncTool.of(CHECK_APPROVAL_DEFINITION,
                    (ctx, request) -> McpSyncResponse.result(handleCheckApproval(CallerContext.require(ctx), request)));
        }
        if (!policy.isVisible(caller, name)) {
            return null;
        }
        return catalog.find(name)
                .map(entry -> McpSyncTool.of(entry.definition(),
                        (ctx, request) -> McpSyncResponse.result(handle(CallerContext.require(ctx), entry, request))))
                .orElse(null);
    }

    /** Applies policy, budget/loop, and risk decisions; routes HIGH-risk calls to the human approval workflow. */
    private McpSchema.CallToolOutcome handle(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
        String toolName = entry.definition().name();
        String argsHash = CanonicalHash.sha256Json(request.arguments() == null ? Map.of() : request.arguments());
        Decision decision = policy.evaluate(caller, toolName, request.arguments(),
                entry.definition().annotations(), entry.pinFloor());
        String ruleLabel = decision.ruleId() == null ? "none" : decision.ruleId();

        log.info("tools/call {} agent={} on_behalf_of={} session={} correlation={} decision={} risk={} rule={} policy={}",
                toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(), caller.correlationId(),
                decision.effect(), decision.risk(), ruleLabel, decision.policyVersion());

        if (decision.effect() == Effect.DENY) {
            log.info("Call denied by policy: tool={} rule={} reason={} correlation={}",
                    toolName, ruleLabel, decision.reason(), caller.correlationId());
            appendQuietly(AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_DENIED, caller)
                    .tool(toolName)
                    .argsHash(argsHash)
                    .decision(Effect.DENY.name())
                    .risk(decision.risk().name())
                    .ruleId(decision.ruleId())
                    .policyVersion(decision.policyVersion())
                    .detail("reason", decision.reason())
                    .build());
            return errorResult("Denied by policy (rule: " + ruleLabel
                    + ", version: " + decision.policyVersion() + "). Correlation: " + caller.correlationId());
        }

        BudgetDecision budgetDecision = budgetService.checkAndConsume(
                caller, toolName, request.arguments(), request.meta());
        if (!(budgetDecision instanceof BudgetDecision.Allowed allowed)) {
            appendQuietly(budgetRejectedAuditEntry(caller, toolName, argsHash, decision, budgetDecision));
            return budgetRejectionResult(caller, toolName, budgetDecision);
        }
        if (allowed.redisFailureAllowed()) {
            boolean recorded = appendBefore(AuditEntry.fromCaller(AuditEventTypes.BUDGET_REDIS_FAILURE_ALLOWED, caller)
                    .tool(toolName)
                    .argsHash(argsHash)
                    .decision(Effect.ALLOW.name())
                    .risk(decision.risk().name())
                    .ruleId(decision.ruleId())
                    .policyVersion(decision.policyVersion())
                    .detail("mode", "allow")
                    .build());
            if (!recorded) {
                return auditUnavailableResult();
            }
        }

        if (decision.risk() == Risk.HIGH) {
            return handleHighRisk(caller, entry, request, decision);
        }
        if (decision.risk() == Risk.MEDIUM) {
            log.warn("Forwarding medium-risk call: tool={} agent={} rule={} correlation={}",
                    toolName, caller.agentId(), ruleLabel, caller.correlationId());
        }
        boolean recorded = appendBefore(AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_FORWARDED, caller)
                .tool(toolName)
                .argsHash(argsHash)
                .decision(Effect.ALLOW.name())
                .risk(decision.risk().name())
                .ruleId(decision.ruleId())
                .policyVersion(decision.policyVersion())
                .build());
        if (!recorded) {
            return auditUnavailableResult();
        }
        long startNanos = System.nanoTime();
        McpSchema.CallToolOutcome outcome;
        try {
            outcome = upstreamInvoker.forward(caller, entry.upstream(), entry.upstreamName(), request);
        }
        catch (RuntimeException e) {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            appendQuietly(AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_COMPLETED, caller)
                    .tool(toolName)
                    .argsHash(argsHash)
                    .decision(Effect.ALLOW.name())
                    .risk(decision.risk().name())
                    .ruleId(decision.ruleId())
                    .policyVersion(decision.policyVersion())
                    .detail("is_error", true)
                    .detail("duration_ms", durationMs)
                    .build());
            throw e;
        }
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        boolean isError = outcome instanceof McpSchema.CallToolResult callResult
                && Boolean.TRUE.equals(callResult.isError());
        String resultHash = CanonicalHash.sha256Json(outcome);
        appendQuietly(AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_COMPLETED, caller)
                .tool(toolName)
                .argsHash(argsHash)
                .decision(Effect.ALLOW.name())
                .risk(decision.risk().name())
                .ruleId(decision.ruleId())
                .policyVersion(decision.policyVersion())
                .detail("is_error", isError)
                .detail("duration_ms", durationMs)
                .detail("result_hash", resultHash)
                .build());
        return outcome;
    }

    /** Opens a PENDING approval record for a HIGH-risk call, waits synchronously briefly, and returns PENDING if undecided. */
    private McpSchema.CallToolResult handleHighRisk(
            CallerContext caller,
            UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request,
            Decision decision) {
        Approval created;
        try {
            created = approvals.create(caller, entry, request.arguments(), decision);
        }
        catch (AuditUnavailableException e) {
            return auditUnavailableResult();
        }
        Duration syncWait = approvalProperties.syncWait();
        long deadlineNanos = System.nanoTime() + syncWait.toNanos();

        Approval current = created;
        while (System.nanoTime() < deadlineNanos) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(SYNC_WAIT_POLL_MS, remainingMs));
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            current = approvals.findOptional(created.id()).orElse(current);
            if (current.status() == ApprovalStatus.APPROVED) {
                return approvals.executeOnce(current, caller);
            }
            if (current.status() == ApprovalStatus.REJECTED) {
                return rejectedResult(current);
            }
            if (current.status() == ApprovalStatus.EXPIRED) {
                return expiredResult(current);
            }
        }
        return pendingErrorResult(current);
    }

    /**
     * Handles the virtual {@code gateway.check_approval} tool.
     * Exempt from budget and loop checks so agents can poll pending approvals repeatedly.
     */
    private McpSchema.CallToolResult handleCheckApproval(CallerContext caller, McpSchema.CallToolRequest request) {
        UUID approvalId = parseApprovalId(request.arguments());
        if (approvalId == null) {
            return errorResult("Approval not found");
        }
        Approval approval = approvals.findOptional(approvalId).orElse(null);
        // Do not leak the existence of another caller's approval.
        if (approval == null || !caller.agentId().equals(approval.agentId())) {
            return errorResult("Approval not found");
        }

        return switch (approval.status()) {
            case APPROVED -> approvals.executeOnce(approval, caller);
            case REJECTED -> rejectedResult(approval);
            case EXPIRED -> expiredResult(approval);
            case PENDING -> !approval.expiresAt().isAfter(approvals.now())
                    ? expiredResult(approval)
                    : pendingStatusResult(approval);
        };
    }

    private static UUID parseApprovalId(Map<String, Object> arguments) {
        if (arguments == null || !(arguments.get("approval_id") instanceof String raw) || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    private McpSchema.CallToolResult pendingErrorResult(Approval approval) {
        String approvalUrl = approvalProperties.approvalUrl(approval.id());
        String message = "This call requires human approval (status: PENDING, approval_id: " + approval.id()
                + "). Approval link: " + approvalUrl
                + ". Check status with the `gateway.check_approval` tool.";
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(pendingStructuredContent(approval.id(), approvalUrl))
                .isError(true)
                .build();
    }

    private McpSchema.CallToolResult pendingStatusResult(Approval approval) {
        String approvalUrl = approvalProperties.approvalUrl(approval.id());
        String message = "Approval pending (approval_id: " + approval.id() + "). Approval link: " + approvalUrl;
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(pendingStructuredContent(approval.id(), approvalUrl))
                .isError(false)
                .build();
    }

    private static Map<String, Object> pendingStructuredContent(UUID approvalId, String approvalUrl) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("approval_id", approvalId.toString());
        content.put("status", ApprovalStatus.PENDING.name());
        content.put("approval_url", approvalUrl);
        return content;
    }

    private static McpSchema.CallToolResult rejectedResult(Approval approval) {
        String reason = approval.decisionReason() == null ? "" : approval.decisionReason();
        String message = "Rejected by approver (approval_id: " + approval.id() + "). Reason: " + reason;
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approval_id", approval.id().toString());
        structured.put("status", ApprovalStatus.REJECTED.name());
        structured.put("reason", reason);
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(structured)
                .isError(true)
                .build();
    }

    private static McpSchema.CallToolResult expiredResult(Approval approval) {
        String message = "Approval expired (approval_id: " + approval.id() + ")";
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approval_id", approval.id().toString());
        structured.put("status", ApprovalStatus.EXPIRED.name());
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(structured)
                .isError(true)
                .build();
    }

    private McpSchema.CallToolResult budgetRejectionResult(
            CallerContext caller,
            String toolName,
            BudgetDecision decision) {
        return switch (decision) {
            case BudgetDecision.BudgetExceeded exceeded -> {
                log.info("Call rejected due to budget limit: tool={} agent={} on_behalf_of={} session={} "
                        + "correlation={} reason=budget_exceeded({}:{}, limit={})",
                        toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                        caller.correlationId(), exceeded.scope(), exceeded.metric(), exceeded.limit());
                Map<String, Object> structured = new LinkedHashMap<>();
                structured.put("vetogate_error", "budget_exceeded");
                structured.put("scope", exceeded.scope());
                structured.put("metric", exceeded.metric());
                structured.put("limit", exceeded.limit());
                structured.put("retry_after_seconds", exceeded.retryAfterSeconds());
                String message = "Budget limit exceeded (scope: " + exceeded.scope()
                        + ", metric: " + exceeded.metric()
                        + ", limit: " + exceeded.limit() + "). Retry after "
                        + exceeded.retryAfterSeconds() + " seconds.";
                yield structuredErrorResult(message, structured);
            }
            case BudgetDecision.LoopDetected loop -> {
                log.info("Call rejected by loop breaker: tool={} agent={} on_behalf_of={} session={} "
                        + "correlation={} reason=loop_detected(retry_after={}s)",
                        toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                        caller.correlationId(), loop.retryAfterSeconds());
                Map<String, Object> structured = new LinkedHashMap<>();
                structured.put("vetogate_error", "loop_detected");
                structured.put("tool", loop.tool());
                structured.put("retry_after_seconds", loop.retryAfterSeconds());
                String message = "Loop detected; circuit opened for tool '" + loop.tool()
                        + "'. Retry after " + loop.retryAfterSeconds() + " seconds.";
                yield structuredErrorResult(message, structured);
            }
            case BudgetDecision.Unavailable ignored -> {
                log.info("Call rejected because budget service is unreachable: tool={} agent={} on_behalf_of={} "
                        + "session={} correlation={} reason=budget_unavailable",
                        toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                        caller.correlationId());
                Map<String, Object> structured = new LinkedHashMap<>();
                structured.put("vetogate_error", "budget_unavailable");
                yield structuredErrorResult(
                        "Budget service unavailable; call rejected for safety",
                        structured);
            }
            case BudgetDecision.InvalidTokenDeclaration ignored -> {
                log.info("Call rejected due to invalid token declaration: tool={} agent={} on_behalf_of={} "
                        + "session={} correlation={} reason=invalid_token_declaration",
                        toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                        caller.correlationId());
                Map<String, Object> structured = new LinkedHashMap<>();
                structured.put("vetogate_error", "invalid_token_declaration");
                yield structuredErrorResult(
                        "Invalid token declaration ('vetogate/tokens'): must be a non-negative integer",
                        structured);
            }
            case BudgetDecision.Allowed ignored -> throw new IllegalStateException("Unexpected Allowed decision");
        };
    }

    private boolean appendBefore(AuditEntry entry) {
        try {
            auditLog.append(entry);
            return true;
        }
        catch (RuntimeException e) {
            log.error("Failed to write required audit record ({}): {}", entry.eventType(), e.toString(), e);
            return auditProperties.onFailure() == AuditFailureMode.ALLOW;
        }
    }

    private void appendQuietly(AuditEntry entry) {
        try {
            auditLog.append(entry);
        }
        catch (RuntimeException e) {
            log.error("Failed to write audit record ({}): {}", entry.eventType(), e.toString(), e);
        }
    }

    private static AuditEntry budgetRejectedAuditEntry(
            CallerContext caller,
            String toolName,
            String argsHash,
            Decision decision,
            BudgetDecision budgetDecision) {
        AuditEntry.Builder builder = AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_REJECTED, caller)
                .tool(toolName)
                .argsHash(argsHash)
                .decision(Effect.DENY.name())
                .risk(decision.risk().name())
                .ruleId(decision.ruleId())
                .policyVersion(decision.policyVersion());
        switch (budgetDecision) {
            case BudgetDecision.BudgetExceeded exceeded -> builder
                    .detail("vetogate_error", "budget_exceeded")
                    .detail("scope", exceeded.scope())
                    .detail("metric", exceeded.metric())
                    .detail("limit", exceeded.limit())
                    .detail("retry_after_seconds", exceeded.retryAfterSeconds());
            case BudgetDecision.LoopDetected loop -> builder
                    .detail("vetogate_error", "loop_detected")
                    .detail("retry_after_seconds", loop.retryAfterSeconds());
            case BudgetDecision.Unavailable ignored -> builder
                    .detail("vetogate_error", "budget_unavailable");
            case BudgetDecision.InvalidTokenDeclaration ignored -> builder
                    .detail("vetogate_error", "invalid_token_declaration");
            case BudgetDecision.Allowed ignored -> throw new IllegalStateException("Unexpected Allowed decision");
        }
        return builder.build();
    }

    private static McpSchema.CallToolResult auditUnavailableResult() {
        return structuredErrorResult(
                "Audit record could not be written; call rejected for safety",
                Map.of("vetogate_error", "audit_unavailable"));
    }

    private static McpSchema.CallToolResult structuredErrorResult(String message, Map<String, Object> structured) {
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(structured)
                .isError(true)
                .build();
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .isError(true)
                .build();
    }
}
