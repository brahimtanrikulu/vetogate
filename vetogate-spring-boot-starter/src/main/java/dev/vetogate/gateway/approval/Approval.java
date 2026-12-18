package dev.vetogate.gateway.approval;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import io.modelcontextprotocol.modern.McpSchema;

/**
 * A single human approval record in the Postgres {@code approvals} table.
 * <p>
 * When an approved call is forwarded to the upstream, only the {@code upstream},
 * {@code upstreamTool}, and {@code arguments} stored in this record are used.
 */
public record Approval(
        UUID id,
        String tool,
        String upstream,
        String upstreamTool,
        Map<String, Object> arguments,
        String agentId,
        String onBehalfOf,
        String sessionId,
        String correlationId,
        String policyVersion,
        String ruleId,
        ApprovalStatus status,
        Instant createdAt,
        Instant expiresAt,
        Instant decidedAt,
        String decidedBy,
        String decisionReason,
        ExecutionState execution,
        McpSchema.CallToolResult result,
        Instant executedAt,
        int version,
        String tenantId) {

    public Approval {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(upstream, "upstream");
        Objects.requireNonNull(upstreamTool, "upstreamTool");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(policyVersion, "policyVersion");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(execution, "execution");
        arguments = arguments == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
    }

    /** Convenience constructor for single-tenant approvals ({@code tenantId = null}). */
    public Approval(
            UUID id,
            String tool,
            String upstream,
            String upstreamTool,
            Map<String, Object> arguments,
            String agentId,
            String onBehalfOf,
            String sessionId,
            String correlationId,
            String policyVersion,
            String ruleId,
            ApprovalStatus status,
            Instant createdAt,
            Instant expiresAt,
            Instant decidedAt,
            String decidedBy,
            String decisionReason,
            ExecutionState execution,
            McpSchema.CallToolResult result,
            Instant executedAt,
            int version) {
        this(id, tool, upstream, upstreamTool, arguments, agentId, onBehalfOf, sessionId, correlationId,
                policyVersion, ruleId, status, createdAt, expiresAt, decidedAt, decidedBy, decisionReason,
                execution, result, executedAt, version, null);
    }
}
