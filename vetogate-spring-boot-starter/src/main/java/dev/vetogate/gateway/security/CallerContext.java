package dev.vetogate.gateway.security;

import java.util.Objects;
import java.util.Optional;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.server.McpRequestContext;

/**
 * Identifies who made a request, on whose behalf, and in which session (ADR-003).
 * <p>
 * Constructed from the verified JWT at the HTTP layer and attached to the MCP request's
 * transport context ({@link McpTransportContext}). The tool catalog and invocation path read
 * caller identity exclusively from here.
 *
 * @param agentId       calling agent; required in the JWT
 * @param onBehalfOf    user on whose behalf the agent acts; {@code null} if absent
 * @param sessionId     counter and correlation key; grants no authority
 * @param correlationId gateway-generated identifier for this HTTP request
 * @param tenantId      tenant identifier when multi-tenant mode is enabled; {@code null} when disabled
 */
public record CallerContext(
        String agentId,
        String onBehalfOf,
        String sessionId,
        String correlationId,
        String tenantId) {

    /** Attribute key used on the servlet request and in the MCP transport context. */
    public static final String KEY = "vetogate.caller";

    public CallerContext {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(correlationId, "correlationId");
    }

    /** Convenience constructor for single-tenant callers ({@code tenantId = null}). */
    public CallerContext(String agentId, String onBehalfOf, String sessionId, String correlationId) {
        this(agentId, onBehalfOf, sessionId, correlationId, null);
    }

    public static Optional<CallerContext> from(McpTransportContext context) {
        return context != null && context.get(KEY) instanceof CallerContext caller
                ? Optional.of(caller)
                : Optional.empty();
    }

    /**
     * Returns the caller attached to the MCP request. Fails closed if missing:
     * an unauthenticated request reaching this point indicates a misconfiguration.
     */
    public static CallerContext require(McpRequestContext request) {
        return from(request.transportContext())
                .orElseThrow(() -> new IllegalStateException("Missing caller identity in MCP request; request rejected"));
    }
}
