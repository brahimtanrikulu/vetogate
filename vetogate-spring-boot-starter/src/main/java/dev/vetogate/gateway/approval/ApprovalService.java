package dev.vetogate.gateway.approval;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.audit.AuditEntry;
import dev.vetogate.gateway.audit.AuditEventTypes;
import dev.vetogate.gateway.audit.AuditFailureMode;
import dev.vetogate.gateway.audit.AuditLog;
import dev.vetogate.gateway.audit.AuditProperties;
import dev.vetogate.gateway.audit.AuditUnavailableException;
import dev.vetogate.gateway.common.CanonicalHash;
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.policy.Risk;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import io.micrometer.observation.Observation;
import io.modelcontextprotocol.modern.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Human-in-the-loop (HITL) approval state machine and idempotent execution service.
 * <p>
 * Enforces separation of duties (the requesting agent or {@code on_behalf_of} user cannot
 * approve or reject their own request), single-execution upstream dispatch, and expiration sweeps.
 */
@Service
public class ApprovalService {

    private static final int MAX_LIST_LIMIT = 100;

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final ApprovalRepository repository;

    private final ApprovalProperties properties;

    private final List<PendingApprovalNotifier> notifiers;

    private final UpstreamInvoker upstreamInvoker;

    private final AuditLog auditLog;

    private final AuditProperties auditProperties;

    private final Clock clock;

    private final VetogateObservations observations;

    @Autowired
    public ApprovalService(
            ApprovalRepository repository,
            ApprovalProperties properties,
            List<PendingApprovalNotifier> notifiers,
            UpstreamInvoker upstreamInvoker,
            AuditLog auditLog,
            AuditProperties auditProperties,
            Optional<Clock> clock,
            VetogateObservations observations) {
        this.repository = repository;
        this.properties = properties;
        this.notifiers = notifiers == null ? List.of() : List.copyOf(notifiers);
        this.upstreamInvoker = upstreamInvoker;
        this.auditLog = auditLog;
        this.auditProperties = auditProperties;
        this.clock = clock.orElse(Clock.systemUTC());
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    public ApprovalService(
            ApprovalRepository repository,
            ApprovalProperties properties,
            List<PendingApprovalNotifier> notifiers,
            UpstreamInvoker upstreamInvoker,
            AuditLog auditLog,
            AuditProperties auditProperties,
            Optional<Clock> clock) {
        this(repository, properties, notifiers, upstreamInvoker, auditLog, auditProperties, clock,
                VetogateObservations.noop());
    }

    /** Returns the current instant according to the application clock. */
    public Instant now() {
        return clock.instant();
    }

    /**
     * Creates a new {@code PENDING} approval record and triggers configured notifications.
     *
     * @param tool         namespaced gateway tool name shown to agents ({@code upstream.tool})
     * @param upstream     configured upstream key
     * @param upstreamName tool name on the upstream server
     */
    public Approval create(
            CallerContext caller,
            String tool,
            String upstream,
            String upstreamName,
            Map<String, Object> arguments,
            Decision decision) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.ttl());
        Approval approval = new Approval(
                UUID.randomUUID(),
                tool,
                upstream,
                upstreamName,
                arguments == null ? Map.of() : arguments,
                caller.agentId(),
                caller.onBehalfOf(),
                caller.sessionId(),
                caller.correlationId(),
                decision.policyVersion(),
                decision.ruleId(),
                ApprovalStatus.PENDING,
                now,
                expiresAt,
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0,
                caller.tenantId());
        AuditEntry requestedAudit = ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_REQUESTED, approval)
                .argsHash(CanonicalHash.sha256Json(approval.arguments()))
                .decision(decision.effect().name())
                .risk(Risk.HIGH.name())
                .build();
        appendRequiredBefore(requestedAudit);
        repository.insert(approval);
        log.info("Approval created: approval_id={} tool={} agent={} on_behalf_of={} expires_at={} correlation={}",
                approval.id(), approval.tool(), approval.agentId(), approval.onBehalfOf(),
                approval.expiresAt(), approval.correlationId());
        for (PendingApprovalNotifier notifier : notifiers) {
            try {
                notifier.notifyPending(approval);
            }
            catch (RuntimeException e) {
                log.warn("Approval notifier {} failed: approval_id={} error={}",
                        notifier.getClass().getSimpleName(), approval.id(), e.toString());
            }
        }
        return approval;
    }

    /** Returns a single approval record, or throws {@link ApprovalNotFoundException} if absent. */
    public Approval findById(UUID id) {
        return findById(id, null);
    }

    /** Returns a single approval record scoped to {@code tenantId} when non-null, or throws {@link ApprovalNotFoundException}. */
    public Approval findById(UUID id, String tenantId) {
        Optional<Approval> found = tenantId == null
                ? repository.findById(id)
                : repository.findByIdAndTenant(id, tenantId);
        return found.orElseThrow(() -> new ApprovalNotFoundException(id));
    }

    /** Returns a single approval record as an {@link Optional}. */
    public Optional<Approval> findOptional(UUID id) {
        return repository.findById(id);
    }

    /** Lists the newest 100 approval records, optionally filtered by status. */
    public List<Approval> list(ApprovalStatus status) {
        return list(status, null);
    }

    /** Lists the newest 100 approval records scoped to {@code tenantId} when non-null, optionally filtered by status. */
    public List<Approval> list(ApprovalStatus status, String tenantId) {
        if (tenantId == null) {
            return status == null
                    ? repository.findAll(MAX_LIST_LIMIT)
                    : repository.findByStatus(status, MAX_LIST_LIMIT);
        }
        return status == null
                ? repository.findByTenant(tenantId, MAX_LIST_LIMIT)
                : repository.findByTenantAndStatus(tenantId, status, MAX_LIST_LIMIT);
    }

    /** Approves a {@code PENDING} record, enforcing separation of duties and conditional state transition rules. */
    public Approval approve(UUID id, String approver, String reason) {
        return approve(id, approver, reason, null);
    }

    /** Approves a {@code PENDING} record scoped to {@code tenantId} when non-null. */
    public Approval approve(UUID id, String approver, String reason, String tenantId) {
        Observation observation = observations.approvalDecide(id, ApprovalStatus.APPROVED.name());
        return observation.observe(() -> {
            Approval current = findById(id, tenantId);
            VetogateObservations.lowIfPresent(observation, VetogateObservations.KEY_TOOL, current.tool());
            enforceSeparationOfDuties(current, approver, "approve");

            String normalizedReason = (reason == null || reason.isBlank()) ? null : reason.trim();
            Instant now = clock.instant();
            int updated = repository.decide(id, current.version(), ApprovalStatus.APPROVED, approver, normalizedReason, now);
            if (updated == 0) {
                throw conflictException(id, now);
            }
            Approval decided = findById(id, tenantId);
            appendAfterQuietly(ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_APPROVED, decided)
                    .argsHash(CanonicalHash.sha256Json(decided.arguments()))
                    .risk(Risk.HIGH.name())
                    .actor(approver)
                    .detail("reason", decided.decisionReason())
                    .build());
            log.info("Approval granted: approval_id={} approver={} tool={} correlation={}",
                    id, approver, decided.tool(), decided.correlationId());
            return decided;
        });
    }

    /** Rejects a {@code PENDING} record; a reason is required and separation of duties is enforced. */
    public Approval reject(UUID id, String approver, String reason) {
        return reject(id, approver, reason, null);
    }

    /** Rejects a {@code PENDING} record scoped to {@code tenantId} when non-null. */
    public Approval reject(UUID id, String approver, String reason, String tenantId) {
        Observation observation = observations.approvalDecide(id, ApprovalStatus.REJECTED.name());
        return observation.observe(() -> {
            if (tenantId != null) {
                findById(id, tenantId);
            }
            if (reason == null || reason.isBlank()) {
                throw new InvalidApprovalRequestException("Rejection reason is required");
            }
            Approval current = findById(id, tenantId);
            VetogateObservations.lowIfPresent(observation, VetogateObservations.KEY_TOOL, current.tool());
            enforceSeparationOfDuties(current, approver, "reject");

            Instant now = clock.instant();
            int updated = repository.decide(id, current.version(), ApprovalStatus.REJECTED, approver, reason.trim(), now);
            if (updated == 0) {
                throw conflictException(id, now);
            }
            Approval decided = findById(id, tenantId);
            appendAfterQuietly(ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_REJECTED, decided)
                    .argsHash(CanonicalHash.sha256Json(decided.arguments()))
                    .risk(Risk.HIGH.name())
                    .actor(approver)
                    .detail("reason", decided.decisionReason())
                    .build());
            log.info("Approval rejected: approval_id={} approver={} tool={} reason={} correlation={}",
                    id, approver, decided.tool(), decided.decisionReason(), decided.correlationId());
            return decided;
        });
    }

    /** Periodically marks all past-due {@code PENDING} records as {@code EXPIRED}. */
    @Scheduled(fixedDelayString = "${vetogate.approval.expiry-check:30s}")
    public int expireDue() {
        List<Approval> expired = repository.expireDueReturning(clock.instant());
        for (Approval approval : expired) {
            appendAfterQuietly(ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_EXPIRED, approval)
                    .argsHash(CanonicalHash.sha256Json(approval.arguments()))
                    .risk(Risk.HIGH.name())
                    .build());
        }
        if (!expired.isEmpty()) {
            log.info("Marked {} past-due approval records as EXPIRED", expired.size());
        }
        else {
            log.debug("No past-due approval records found");
        }
        return expired.size();
    }

    /**
     * Periodically transitions approved records stuck in {@code RUNNING} longer than
     * {@link ApprovalProperties#stuckExecutionTimeout()} to {@code UNKNOWN} using optimistic locking.
     * <p>
     * Stuck executions are never retried automatically because the upstream side effect may have
     * already completed before a process crash; a human must reconcile the upstream system.
     *
     * @return number of stuck {@code RUNNING} records transitioned to {@code UNKNOWN}
     */
    @Scheduled(fixedDelayString = "${vetogate.approval.expiry-check:30s}")
    public int markStuckExecutionsUnknown() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(properties.stuckExecutionTimeout());
        List<Approval> stuck = repository.findStuckRunning(cutoff);
        int transitioned = 0;
        for (Approval approval : stuck) {
            int updated = repository.markExecutionUnknown(approval.id(), approval.version());
            if (updated == 1) {
                transitioned++;
                appendAfterQuietly(ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_EXECUTION_UNKNOWN, approval)
                        .argsHash(CanonicalHash.sha256Json(approval.arguments()))
                        .risk(Risk.HIGH.name())
                        .detail("timeout_seconds", properties.stuckExecutionTimeout().toSeconds())
                        .build());
                log.warn("Marked stuck RUNNING approval execution as UNKNOWN after {}: "
                        + "approval_id={} tool={} agent={} correlation={}",
                        properties.stuckExecutionTimeout(), approval.id(), approval.tool(),
                        approval.agentId(), approval.correlationId());
            }
        }
        return transitioned;
    }

    /**
     * Dispatches an approved call to the upstream at most once (idempotent execution).
     * <p>
     * First attempts an atomic {@code APPROVED + NOT_STARTED -> RUNNING} transition in the database.
     * The winning call invokes the upstream using only the {@code upstream}, {@code upstreamTool}, and
     * {@code arguments} persisted in the record, then stores the result as {@code DONE}.
     * Subsequent calls return the stored result without contacting the upstream.
     * <p>
     * <b>Fail-closed rule:</b> if the upstream returns an error, the result is stored as {@code DONE}
     * with {@code isError=true} and is not automatically retried. A record left in {@code RUNNING}
     * (e.g., due to a process crash) transitions to {@code UNKNOWN} after
     * {@code vetogate.approval.stuck-execution-timeout} and is never automatically re-executed;
     * {@code gateway.check_approval} returns an error instructing human reconciliation.
     */
    public McpSchema.CallToolResult executeOnce(Approval approval, CallerContext caller) {
        Instant now = clock.instant();
        int claimed = repository.claimForExecution(approval.id(), now);
        if (claimed == 1) {
            long startNanos = System.nanoTime();
            McpSchema.CallToolResult result = invokeUpstream(approval, caller);
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            repository.completeExecution(approval.id(), result, clock.instant());
            boolean isError = Boolean.TRUE.equals(result.isError());
            String resultHash = CanonicalHash.sha256Json(result);
            appendAfterQuietly(ApprovalAuditEntries.from(AuditEventTypes.APPROVAL_EXECUTED, approval)
                    .sessionId(caller.sessionId())
                    .correlationId(caller.correlationId())
                    .argsHash(CanonicalHash.sha256Json(approval.arguments()))
                    .risk(Risk.HIGH.name())
                    .actor(approval.decidedBy())
                    .detail("is_error", isError)
                    .detail("result_hash", resultHash)
                    .detail("duration_ms", durationMs)
                    .build());
            log.info("Executed approved call: approval_id={} tool={} isError={} correlation={}",
                    approval.id(), approval.tool(), isError, caller.correlationId());
            return result;
        }

        Approval current = repository.findById(approval.id()).orElse(null);
        if (current == null) {
            return errorResult("Approval not found");
        }
        if (current.execution() == ExecutionState.DONE) {
            return current.result() != null
                    ? current.result()
                    : errorResult("Stored result for approved call was not found (approval_id: " + current.id() + ")");
        }
        if (current.execution() == ExecutionState.RUNNING) {
            return errorResult("Approved call is currently executing; please poll again shortly (approval_id: "
                    + current.id() + ")");
        }
        if (current.execution() == ExecutionState.UNKNOWN) {
            return unknownExecutionErrorResult(current);
        }
        if (current.status() == ApprovalStatus.REJECTED) {
            return errorResult("Rejected by approver (approval_id: " + current.id() + "). Reason: "
                    + current.decisionReason());
        }
        if (current.status() == ApprovalStatus.EXPIRED || !current.expiresAt().isAfter(now)) {
            return errorResult("Approval expired (approval_id: " + current.id() + ")");
        }
        return errorResult("Approval is not yet ready for execution (approval_id: " + current.id()
                + ", status: " + current.status() + ")");
    }

    private McpSchema.CallToolResult invokeUpstream(Approval approval, CallerContext caller) {
        try {
            McpSchema.CallToolOutcome outcome = upstreamInvoker.call(
                    caller, approval.upstream(), approval.upstreamTool(), approval.arguments());
            if (outcome instanceof McpSchema.CallToolResult callResult) {
                return callResult;
            }
            // Multi-turn InputRequiredResult is not supported for approved executions and is not retried.
            log.warn("Approved call requested additional input; not supported: approval_id={} tool={}",
                    approval.id(), approval.tool());
            return errorResult("Approved call requested additional input, which is not supported (approval_id: "
                    + approval.id() + ")");
        }
        catch (RuntimeException e) {
            log.warn("Upstream '{}' failed while executing approved call: approval_id={} error={}",
                    approval.upstream(), approval.id(), e.toString());
            return errorResult("Approved call failed: upstream '" + approval.upstream()
                    + "' returned an error (approval_id: " + approval.id() + "). Correlation: " + caller.correlationId());
        }
    }

    private static void enforceSeparationOfDuties(Approval approval, String approver, String action) {
        if (approver == null || approver.isBlank()) {
            throw new SeparationOfDutiesException("Approver identity not found");
        }
        if (approver.equals(approval.agentId())) {
            throw new SeparationOfDutiesException(
                    "Separation of duties violation: the requesting agent cannot " + action + " its own request");
        }
        if (approval.onBehalfOf() != null && approver.equals(approval.onBehalfOf())) {
            throw new SeparationOfDutiesException(
                    "Separation of duties violation: the on-behalf-of user cannot " + action + " their own request");
        }
    }

    private ApprovalConflictException conflictException(UUID id, Instant now) {
        Approval latest = repository.findById(id).orElse(null);
        if (latest == null) {
            return new ApprovalConflictException("Approval record no longer exists: " + id);
        }
        ApprovalStatus effectiveStatus = (latest.status() == ApprovalStatus.PENDING && !latest.expiresAt().isAfter(now))
                ? ApprovalStatus.EXPIRED
                : latest.status();
        return new ApprovalConflictException(
                "Approval cannot be decided; current status: " + effectiveStatus);
    }

    private void appendRequiredBefore(AuditEntry entry) {
        try {
            auditLog.append(entry);
        }
        catch (RuntimeException e) {
            log.error("Failed to write required audit record ({}): {}", entry.eventType(), e.toString(), e);
            if (auditProperties.onFailure() == AuditFailureMode.DENY) {
                throw new AuditUnavailableException("Audit record could not be written", e);
            }
        }
    }

    private void appendAfterQuietly(AuditEntry entry) {
        try {
            auditLog.append(entry);
        }
        catch (RuntimeException e) {
            log.error("Failed to write audit record ({}): {}", entry.eventType(), e.toString(), e);
        }
    }

    private static McpSchema.CallToolResult unknownExecutionErrorResult(Approval approval) {
        String message = "Execution outcome is unknown for this approved call (approval_id: " + approval.id()
                + "). The upstream operation may or may not have completed and will not be retried automatically; "
                + "a human must check the upstream system and reconcile before retrying.";
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approval_id", approval.id().toString());
        structured.put("status", approval.status().name());
        structured.put("execution", ExecutionState.UNKNOWN.name());
        structured.put("vetogate_error", "execution_unknown");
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
