package dev.vetogate.gateway.policy;

import java.util.Map;

import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;

/**
 * Policy decision contract used by the gateway to authorize tool calls, filter catalog visibility,
 * and supply static schema pins.
 */
public interface PolicyDecider {

    /** Returns the active policy version identifier recorded in logs and audit events. */
    String policyVersion();

    /** Returns static schema pins ({@code catalogName -> lowercase sha256 hex}). */
    Map<String, String> pins();

    /**
     * Evaluates a {@code tools/call} request.
     *
     * @param caller      calling agent and user context
     * @param toolName    catalog tool name ({@code upstream.tool})
     * @param arguments   call arguments (may be {@code null})
     * @param annotations upstream tool annotations (may be {@code null})
     * @param pinFloor    schema pin risk floor ({@link Risk#LOW} if {@code null})
     */
    Decision evaluate(
            CallerContext caller,
            String toolName,
            Map<String, Object> arguments,
            McpSchema.ToolAnnotations annotations,
            Risk pinFloor);

    /**
     * Determines whether a tool should be visible to this caller in a {@code tools/list} response.
     *
     * @param caller   calling agent and user context
     * @param toolName catalog tool name ({@code upstream.tool})
     */
    boolean isVisible(CallerContext caller, String toolName);
}
