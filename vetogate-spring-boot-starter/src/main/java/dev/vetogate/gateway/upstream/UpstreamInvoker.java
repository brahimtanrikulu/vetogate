package dev.vetogate.gateway.upstream;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.budget.BudgetService;
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.security.CallerContext;
import io.micrometer.observation.Observation;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Shared component that dispatches tool calls to upstream MCP servers.
 * <p>
 * Used by both direct ({@code LOW}/{@code MEDIUM}) calls and human-approved ({@code HIGH})
 * executions; the correlation ID is always propagated to the upstream from the executing
 * {@link CallerContext}, and the trace context (when tracing export is on) goes in the request
 * {@code _meta} for every transport.
 */
@Component
public class UpstreamInvoker {

    private static final Logger log = LoggerFactory.getLogger(UpstreamInvoker.class);

    private final UpstreamClients upstreams;

    private final BudgetService budgetService;

    private final VetogateObservations observations;

    @Autowired
    public UpstreamInvoker(
            UpstreamClients upstreams,
            BudgetService budgetService,
            VetogateObservations observations) {
        this.upstreams = upstreams;
        this.budgetService = budgetService;
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    public UpstreamInvoker(UpstreamClients upstreams, BudgetService budgetService) {
        this(upstreams, budgetService, VetogateObservations.noop());
    }

    /**
     * Forwards the call verbatim to the upstream, preserving MRTR fields ({@code inputResponses},
     * {@code requestState}). Protocol errors ({@link McpException}) are propagated directly to
     * the agent; connection and timeout failures are turned into safe error results.
     */
    public McpSchema.CallToolOutcome forward(
            CallerContext caller,
            String upstream,
            String upstreamTool,
            McpSchema.CallToolRequest request) {
        Observation observation = observations.upstreamCall(upstream, catalogToolName(upstream, upstreamTool));
        return observation.observe(() -> {
            McpSyncClient client;
            try {
                client = requireClient(upstream);
            }
            catch (RuntimeException e) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_OUTCOME,
                        VetogateObservations.OUTCOME_ERROR);
                throw e;
            }
            long startNanos = System.nanoTime();
            try {
                McpSchema.CallToolOutcome outcome = upstreams.asCaller(caller, () -> {
                    var call = client.tool(upstreamTool)
                            .arguments(request.arguments() == null ? Map.of() : request.arguments());
                    if (request.inputResponses() != null) {
                        call = call.inputResponses(request.inputResponses());
                    }
                    if (request.requestState() != null) {
                        call = call.requestState(request.requestState());
                    }
                    return withTraceMeta(call).callOnce();
                });
                recordOutcome(observation, outcome);
                return outcome;
            }
            catch (McpException e) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_OUTCOME,
                        VetogateObservations.OUTCOME_ERROR);
                // Propagate upstream protocol errors (e.g. invalid parameters) directly to the agent.
                throw e;
            }
            catch (RuntimeException e) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_OUTCOME,
                        VetogateObservations.OUTCOME_ERROR);
                observation.error(e);
                // Connection or timeout failure: do not leak internal details to the agent; correlate via log.
                log.warn("Upstream '{}' call failed: {}", upstream, e.toString());
                return McpSchema.CallToolResult.builder()
                        .addContent(McpSchema.TextContent.builder(
                                "Upstream '" + upstream + "' is currently unavailable. Correlation: " + caller.correlationId())
                                .build())
                        .isError(true)
                        .build();
            }
            finally {
                recordElapsed(caller, startNanos);
            }
        });
    }

    /**
     * Performs a single-turn upstream call with persisted arguments (for approved executions).
     * Exceptions propagate to the caller so execution state can be recorded fail-closed.
     */
    public McpSchema.CallToolOutcome call(
            CallerContext caller,
            String upstream,
            String upstreamTool,
            Map<String, Object> arguments) {
        Observation observation = observations.upstreamCall(upstream, catalogToolName(upstream, upstreamTool));
        return observation.observe(() -> {
            McpSyncClient client;
            try {
                client = requireClient(upstream);
            }
            catch (RuntimeException e) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_OUTCOME,
                        VetogateObservations.OUTCOME_ERROR);
                throw e;
            }
            Map<String, Object> safeArgs = arguments == null ? Map.of() : arguments;
            long startNanos = System.nanoTime();
            try {
                McpSchema.CallToolOutcome outcome = upstreams.asCaller(caller, () ->
                        withTraceMeta(client.tool(upstreamTool).arguments(safeArgs)).callOnce());
                recordOutcome(observation, outcome);
                return outcome;
            }
            catch (RuntimeException e) {
                observation.lowCardinalityKeyValue(VetogateObservations.KEY_OUTCOME,
                        VetogateObservations.OUTCOME_ERROR);
                throw e;
            }
            finally {
                recordElapsed(caller, startNanos);
            }
        });
    }

    /**
     * Adds the gateway's own trace context to the upstream request {@code _meta}. The agent's
     * {@code _meta} is never forwarded: the upstream sees the gateway span as its parent, and
     * baggage or other keys from the agent do not pass through.
     */
    private McpSyncClient.ToolSpec withTraceMeta(McpSyncClient.ToolSpec call) {
        Map<String, Object> traceMeta = upstreams.traceMeta();
        return traceMeta.isEmpty() ? call : call.meta(traceMeta);
    }

    private static void recordOutcome(Observation observation, McpSchema.CallToolOutcome outcome) {
        boolean isError = outcome instanceof McpSchema.CallToolResult callResult
                && Boolean.TRUE.equals(callResult.isError());
        observation.lowCardinalityKeyValue(
                VetogateObservations.KEY_OUTCOME,
                isError ? VetogateObservations.OUTCOME_ERROR : VetogateObservations.OUTCOME_SUCCESS);
    }

    private static String catalogToolName(String upstream, String upstreamTool) {
        return upstream + "." + upstreamTool;
    }

    private void recordElapsed(CallerContext caller, long startNanos) {
        long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        budgetService.recordDuration(caller, elapsedMs);
    }

    private McpSyncClient requireClient(String upstream) {
        return upstreams.get(upstream)
                .orElseThrow(() -> new IllegalStateException("Upstream not found: " + upstream));
    }
}
