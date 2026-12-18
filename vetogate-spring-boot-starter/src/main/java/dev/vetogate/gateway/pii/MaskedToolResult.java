package dev.vetogate.gateway.pii;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import io.modelcontextprotocol.modern.McpSchema;

/**
 * Result of masking an MCP {@link McpSchema.CallToolResult}.
 *
 * @param result masked tool result (same instance as the input when nothing matched)
 * @param counts number of masked occurrences per detector type across text and structured content
 */
public record MaskedToolResult(McpSchema.CallToolResult result, Map<String, Integer> counts) {

    public MaskedToolResult {
        counts = (counts == null || counts.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(counts));
    }

    /** Returns {@code true} if at least one PII span was masked. */
    public boolean masked() {
        return !counts.isEmpty();
    }
}
