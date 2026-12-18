package dev.vetogate.gateway.catalog;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.pii.MaskedToolResult;
import dev.vetogate.gateway.pii.PiiMasker;
import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.policy.Effect;
import dev.vetogate.gateway.policy.PolicyDecider;
import dev.vetogate.gateway.policy.Risk;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.tenancy.TenancyProperties;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import io.micrometer.observation.Observation;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Gateway tool catalog and single invocation entry point.
 * <p>
 * Replaces Spring AI's default in-memory repository (which is
 * {@code @ConditionalOnMissingBean}). Every {@code tools/list} and {@code tools/call}
 * arrives here with the caller's context ({@link McpRequestContext}). Unauthenticated
 * requests are rejected; visibility and invocation decisions are enforced via {@link PolicyDecider}.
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

    private final PolicyDecider policy;

    private final ApprovalService approvals;

    private final ApprovalProperties approvalProperties;

    private final BudgetService budgetService;

    private final AuditLog auditLog;

    private final AuditProperties auditProperties;

    private final PiiMasker piiMasker;

    private final VetogateObservations observations;

    private final TenancyProperties tenancyProperties;

    @Autowired
    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyDecider policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties,
            BudgetService budgetService,
            AuditLog auditLog,
            AuditProperties auditProperties,
            PiiMasker piiMasker,
            VetogateObservations observations,
            TenancyProperties tenancyProperties) {
        this.catalog = catalog;
        this.upstreamInvoker = upstreamInvoker;
        this.policy = policy;
        this.approvals = approvals;
        this.approvalProperties = approvalProperties;
        this.budgetService = budgetService;
        this.auditLog = auditLog;
        this.auditProperties = auditProperties;
        this.piiMasker = Objects.requireNonNull(piiMasker, "piiMasker");
        this.observations = Objects.requireNonNull(observations, "observations");
        this.tenancyProperties = Objects.requireNonNull(tenancyProperties, "tenancyProperties");
    }

    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyDecider policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties,
            BudgetService budgetService,
            AuditLog auditLog,
            AuditProperties auditProperties,
            PiiMasker piiMasker,
            VetogateObservations observations) {
        this(catalog, upstreamInvoker, policy, approvals, approvalProperties, budgetService, auditLog,
                auditProperties, piiMasker, observations, TenancyProperties.disabled());
    }

    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyDecider policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties,
            BudgetService budgetService,
            AuditLog auditLog,
            AuditProperties auditProperties,
            PiiMasker piiMasker) {
        this(catalog, upstreamInvoker, policy, approvals, approvalProperties, budgetService, auditLog,
                auditProperties, piiMasker, VetogateObservations.noop());
    }

    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyDecider policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties,
            BudgetService budgetService,
            AuditLog auditLog,
            AuditProperties auditProperties) {
        this(catalog, upstreamInvoker, policy, approvals, approvalProperties, budgetService, auditLog,
                auditProperties, PiiMasker.disabled(), VetogateObservations.noop());
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        CallerContext caller = CallerContext.require(context);
        List<McpSchema.Tool> candidates;
        if (tenancyProperties.enabled()) {
            List<String> allowedUpstreams = tenancyProperties.tenant(caller.tenantId())
                    .map(TenancyProperties.Tenant::upstreams)
                    .orElse(List.of());
            candidates = catalog.allForUpstreams(allowedUpstreams);
        }
        else {
            candidates = catalog.all();
        }
        List<McpSchema.Tool> visible = new ArrayList<>();
        for (McpSchema.Tool tool : candidates) {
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
        if (tenancyProperties.enabled()) {
            String upstream = UpstreamToolCatalog.upstreamOf(name);
            if (upstream == null || !tenancyProperties.allowsUpstream(caller.tenantId(), upstream)) {
                return null;
            }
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
        Observation observation = observations.toolCall(toolName, entry.upstream(), caller, request.meta());
        return observation.observe(() -> handleObserved(caller, entry, request, observation));
    }

    private McpSchema.CallToolOutcome handleObserved(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request, Observation observation) {
        String toolName = entry.definition().name();
        String argsHash = CanonicalHash.sha256Json(request.arguments() == null ? Map.of() : request.arguments());
        Decision decision = evaluatePolicy(caller, entry, request);
        VetogateObservations.lowIfPresent(observation, VetogateObservations.KEY_RISK, decision.risk().name());
        VetogateObservations.highIfPresent(observation, VetogateObservations.KEY_RULE, decision.ruleId());
        VetogateObservations.highIfPresent(observation, VetogateObservations.KEY_POLICY_VERSION,
                decision.policyVersion());
        String ruleLabel = decision.ruleId() == null ? "none" : decision.ruleId();

        log.info("tools/call {} agent={} on_behalf_of={} session={} correlation={} decision={} risk={} rule={} policy={}",
                toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(), caller.correlationId(),
                decision.effect(), decision.risk(), ruleLabel, decision.policyVersion());

        if (decision.effect() == Effect.DENY) {
            observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_DENY);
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
            observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    VetogateObservations.DECISION_BUDGET_REJECTED);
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
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                        VetogateObservations.DECISION_AUDIT_UNAVAILABLE);
                return auditUnavailableResult();
            }
        }

        if (decision.risk() == Risk.HIGH) {
            return handleHighRisk(caller, entry, request, decision, observation);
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
            observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    VetogateObservations.DECISION_AUDIT_UNAVAILABLE);
            return auditUnavailableResult();
        }
        observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_ALLOW);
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
        McpSchema.CallToolOutcome returnedOutcome = outcome;
        Map<String, Integer> piiCounts = Map.of();
        if (outcome instanceof McpSchema.CallToolResult callResult && piiMasker.appliesTo(toolName)) {
            MaskedToolResult masked = piiMasker.maskResult(callResult);
            returnedOutcome = masked.result();
            piiCounts = masked.counts();
        }
        AuditEntry.Builder completedAudit = AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_COMPLETED, caller)
                .tool(toolName)
                .argsHash(argsHash)
                .decision(Effect.ALLOW.name())
                .risk(decision.risk().name())
                .ruleId(decision.ruleId())
                .policyVersion(decision.policyVersion())
                .detail("is_error", isError)
                .detail("duration_ms", durationMs)
                .detail("result_hash", resultHash);
        if (!piiCounts.isEmpty()) {
            completedAudit.detail("pii_masked", piiCounts);
        }
        appendQuietly(completedAudit.build());
        return returnedOutcome;
    }

    private Decision evaluatePolicy(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
        String toolName = entry.definition().name();
        Observation policyObservation = observations.policyEvaluate(toolName);
        return policyObservation.observe(() -> {
            Decision decision = policy.evaluate(caller, toolName, request.arguments(),
                    entry.definition().annotations(), entry.pinFloor());
            VetogateObservations.lowIfPresent(policyObservation, VetogateObservations.KEY_DECISION,
                    decision.effect().name());
            VetogateObservations.lowIfPresent(policyObservation, VetogateObservations.KEY_RISK,
                    decision.risk().name());
            VetogateObservations.highIfPresent(policyObservation, VetogateObservations.KEY_RULE, decision.ruleId());
            VetogateObservations.highIfPresent(policyObservation, VetogateObservations.KEY_POLICY_VERSION,
                    decision.policyVersion());
            return decision;
        });
    }

    /** Opens a PENDING approval record for a HIGH-risk call, waits synchronously briefly, and returns PENDING if undecided. */
    private McpSchema.CallToolResult handleHighRisk(
            CallerContext caller,
            UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request,
            Decision decision,
            Observation toolCallObservation) {
        Approval created;
        try {
            created = approvals.create(
                    caller,
                    entry.definition().name(),
                    entry.upstream(),
                    entry.upstreamName(),
                    request.arguments(),
                    decision);
        }
        catch (AuditUnavailableException e) {
            toolCallObservation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    VetogateObservations.DECISION_AUDIT_UNAVAILABLE);
            toolCallObservation.error(e);
            return auditUnavailableResult();
        }
        VetogateObservations.highIfPresent(toolCallObservation, VetogateObservations.KEY_APPROVAL_ID,
                created.id().toString());

        Approval current = waitForApprovalDecision(created);
        if (current.status() == ApprovalStatus.APPROVED) {
            toolCallObservation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    ApprovalStatus.APPROVED.name());
            return maskForAgent(current.tool(), approvals.executeOnce(current, caller));
        }
        if (current.status() == ApprovalStatus.REJECTED) {
            toolCallObservation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    ApprovalStatus.REJECTED.name());
            return rejectedResult(current);
        }
        if (current.status() == ApprovalStatus.EXPIRED) {
            toolCallObservation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                    ApprovalStatus.EXPIRED.name());
            return expiredResult(current);
        }
        toolCallObservation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                VetogateObservations.DECISION_PENDING);
        return pendingErrorResult(current);
    }

    private Approval waitForApprovalDecision(Approval created) {
        Observation waitObservation = observations.approvalWait(created.tool(), created.id());
        return waitObservation.observe(() -> {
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
                if (current.status() != ApprovalStatus.PENDING) {
                    break;
                }
            }
            VetogateObservations.lowIfPresent(waitObservation, VetogateObservations.KEY_DECISION,
                    current.status().name());
            return current;
        });
    }

    /**
     * Handles the virtual {@code gateway.check_approval} tool.
     * Exempt from budget and loop checks so agents can poll pending approvals repeatedly.
     */
    private McpSchema.CallToolResult handleCheckApproval(CallerContext caller, McpSchema.CallToolRequest request) {
        Observation observation = observations.toolCall(CHECK_APPROVAL_TOOL, "gateway", caller, request.meta());
        return observation.observe(() -> {
            UUID approvalId = parseApprovalId(request.arguments());
            if (approvalId == null) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                        VetogateObservations.DECISION_DENY);
                return errorResult("Approval not found");
            }
            Approval approval = approvals.findOptional(approvalId).orElse(null);
            // Do not leak the existence of another caller's or another tenant's approval.
            if (approval == null
                    || !caller.agentId().equals(approval.agentId())
                    || !Objects.equals(caller.tenantId(), approval.tenantId())) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                        VetogateObservations.DECISION_DENY);
                return errorResult("Approval not found");
            }

            VetogateObservations.highIfPresent(observation, VetogateObservations.KEY_APPROVAL_ID,
                    approval.id().toString());
            VetogateObservations.lowIfPresent(observation, VetogateObservations.KEY_RISK, Risk.HIGH.name());
            return switch (approval.status()) {
                case APPROVED -> {
                    observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                            ApprovalStatus.APPROVED.name());
                    yield maskForAgent(approval.tool(), approvals.executeOnce(approval, caller));
                }
                case REJECTED -> {
                    observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                            ApprovalStatus.REJECTED.name());
                    yield rejectedResult(approval);
                }
                case EXPIRED -> {
                    observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                            ApprovalStatus.EXPIRED.name());
                    yield expiredResult(approval);
                }
                case PENDING -> {
                    boolean expired = !approval.expiresAt().isAfter(approvals.now());
                    observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION,
                            expired ? ApprovalStatus.EXPIRED.name() : VetogateObservations.DECISION_PENDING);
                    yield expired ? expiredResult(approval) : pendingStatusResult(approval);
                }
            };
        });
    }

    private McpSchema.CallToolResult maskForAgent(String toolName, McpSchema.CallToolResult result) {
        return piiMasker.appliesTo(toolName) ? piiMasker.mask(result) : result;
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
