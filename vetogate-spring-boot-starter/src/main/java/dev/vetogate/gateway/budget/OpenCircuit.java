package dev.vetogate.gateway.budget;

import java.time.Instant;

/**
 * Open circuit summary returned by the management API ({@code GET /api/circuits}).
 *
 * @param id                circuit ID (32 lowercase hex characters)
 * @param agentId           agent that tripped the circuit
 * @param onBehalfOf        on-behalf-of user (or {@code null} if absent)
 * @param tool              catalog tool name
 * @param openedAt          timestamp when the circuit opened
 * @param retryAfterSeconds seconds remaining until the cooldown expires
 */
public record OpenCircuit(
        String id,
        String agentId,
        String onBehalfOf,
        String tool,
        Instant openedAt,
        long retryAfterSeconds) {
}
