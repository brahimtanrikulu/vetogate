package dev.vetogate.gateway.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import dev.vetogate.gateway.security.CallerContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.Propagator;
import io.micrometer.observation.transport.ReceiverContext;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Central Micrometer {@link Observation} factory and naming constants for Vetogate.
 * <p>
 * Resolves the host application's {@link ObservationRegistry} when available and falls back to
 * {@link ObservationRegistry#NOOP} so the starter stays independent of OpenTelemetry and Actuator.
 * <p>
 * <b>Trace context in {@code _meta}:</b> MCP clients instrumented with OpenTelemetry put
 * {@code traceparent} in the request {@code _meta} rather than in an HTTP header. When it names a
 * different trace than the current span, the {@value #TOOL_CALL} observation continues the trace
 * from {@code _meta} (as a remote parent), so the gateway's spans join the agent's trace.
 * <p>
 * <b>Privacy rule:</b> tool argument values, tool results, tokens, and secrets must never be
 * attached to observation key values.
 */
@Component
public class VetogateObservations {

    // Observation names
    public static final String TOOL_CALL = "vetogate.tool.call";
    public static final String POLICY_EVALUATE = "vetogate.policy.evaluate";
    public static final String BUDGET_CHECK = "vetogate.budget.check";
    public static final String AUDIT_APPEND = "vetogate.audit.append";
    public static final String UPSTREAM_CALL = "vetogate.upstream.call";
    public static final String APPROVAL_WAIT = "vetogate.approval.wait";
    public static final String APPROVAL_DECIDE = "vetogate.approval.decide";

    // Low-cardinality keys
    public static final String KEY_TOOL = "vetogate.tool";
    public static final String KEY_UPSTREAM = "vetogate.upstream";
    public static final String KEY_DECISION = "vetogate.decision";
    public static final String KEY_RISK = "vetogate.risk";
    public static final String KEY_OUTCOME = "outcome";
    public static final String KEY_EVENT_TYPE = "vetogate.event_type";

    // High-cardinality keys
    public static final String KEY_AGENT = "vetogate.agent";
    public static final String KEY_ON_BEHALF_OF = "vetogate.on_behalf_of";
    public static final String KEY_SESSION = "vetogate.session";
    public static final String KEY_CORRELATION_ID = "vetogate.correlation_id";
    public static final String KEY_RULE = "vetogate.rule";
    public static final String KEY_POLICY_VERSION = "vetogate.policy_version";
    public static final String KEY_APPROVAL_ID = "vetogate.approval_id";

    // Standard low-cardinality values
    public static final String OUTCOME_SUCCESS = "success";
    public static final String OUTCOME_ERROR = "error";

    public static final String DECISION_ALLOW = "ALLOW";
    public static final String DECISION_DENY = "DENY";
    public static final String DECISION_PENDING = "PENDING";
    public static final String DECISION_BUDGET_REJECTED = "BUDGET_REJECTED";
    public static final String DECISION_AUDIT_UNAVAILABLE = "AUDIT_UNAVAILABLE";

    private static final Pattern TRACE_PARENT = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}");

    private static final String ZERO_TRACE_ID = "0".repeat(32);

    private static final String ZERO_SPAN_ID = "0".repeat(16);

    private static final int MAX_TRACE_STATE_LENGTH = 512;

    private static final Propagator.Getter<Map<String, String>> META_GETTER = Map::get;

    private final ObservationRegistry registry;

    private final TraceHeaders traceHeaders;

    @Autowired
    public VetogateObservations(
            ObjectProvider<ObservationRegistry> registryProvider,
            ObjectProvider<TraceHeaders> traceHeadersProvider) {
        this(registryProvider == null
                        ? ObservationRegistry.NOOP
                        : registryProvider.getIfAvailable(() -> ObservationRegistry.NOOP),
                traceHeadersProvider == null
                        ? TraceHeaders.none()
                        : traceHeadersProvider.getIfAvailable(TraceHeaders::none));
    }

    public VetogateObservations(ObservationRegistry registry) {
        this(registry, TraceHeaders.none());
    }

    public VetogateObservations(ObservationRegistry registry, TraceHeaders traceHeaders) {
        this.registry = registry != null ? registry : ObservationRegistry.NOOP;
        this.traceHeaders = traceHeaders != null ? traceHeaders : TraceHeaders.none();
    }

    /** Returns a no-op instance suitable for tests without Spring or Micrometer wiring. */
    public static VetogateObservations noop() {
        return new VetogateObservations(ObservationRegistry.NOOP);
    }

    public ObservationRegistry registry() {
        return registry;
    }

    /** Creates an unstarted {@value #TOOL_CALL} observation populated with tool and caller metadata. */
    public Observation toolCall(String toolName, String upstream, CallerContext caller) {
        return toolCall(toolName, upstream, caller, null);
    }

    /**
     * Creates an unstarted {@value #TOOL_CALL} observation. When the request {@code _meta} carries
     * a valid W3C {@code traceparent} for another trace than the current span, the observation
     * continues that trace. Only {@code traceparent} and {@code tracestate} are read; baggage is
     * ignored.
     */
    public Observation toolCall(String toolName, String upstream, CallerContext caller, Map<String, Object> meta) {
        Map<String, String> remoteParent = remoteParentFromMeta(meta);
        Observation observation;
        if (remoteParent.isEmpty()) {
            observation = Observation.createNotStarted(TOOL_CALL, registry);
        }
        else {
            ReceiverContext<Map<String, String>> context = new ReceiverContext<>(META_GETTER, Kind.SERVER);
            context.setCarrier(remoteParent);
            observation = Observation.createNotStarted(TOOL_CALL, () -> context, registry);
        }
        lowIfPresent(observation, KEY_TOOL, toolName);
        lowIfPresent(observation, KEY_UPSTREAM, upstream);
        if (caller != null) {
            highIfPresent(observation, KEY_AGENT, caller.agentId());
            highIfPresent(observation, KEY_ON_BEHALF_OF, caller.onBehalfOf());
            highIfPresent(observation, KEY_SESSION, caller.sessionId());
            highIfPresent(observation, KEY_CORRELATION_ID, caller.correlationId());
        }
        return observation;
    }

    /**
     * Returns the W3C trace context from {@code _meta} to continue, or an empty map when there is
     * none, it is malformed, W3C propagation is not active, or the current span already belongs to
     * that trace (the agent sent the same context as an HTTP header).
     */
    Map<String, String> remoteParentFromMeta(Map<String, Object> meta) {
        if (meta == null || !(meta.get("traceparent") instanceof String traceParent)) {
            return Map.of();
        }
        var parent = TRACE_PARENT.matcher(traceParent);
        if (!parent.matches() || parent.group(1).equals(ZERO_TRACE_ID) || parent.group(2).equals(ZERO_SPAN_ID)) {
            return Map.of();
        }
        String current = traceHeaders.current().get("traceparent");
        if (current == null) {
            // Tracing export is off or W3C propagation is not configured: extraction would start a new trace.
            return Map.of();
        }
        var currentParent = TRACE_PARENT.matcher(current);
        if (currentParent.matches() && currentParent.group(1).equals(parent.group(1))) {
            return Map.of();
        }
        Map<String, String> carrier = new LinkedHashMap<>();
        carrier.put("traceparent", traceParent);
        if (meta.get("tracestate") instanceof String traceState
                && !traceState.isBlank() && traceState.length() <= MAX_TRACE_STATE_LENGTH) {
            carrier.put("tracestate", traceState);
        }
        return carrier;
    }

    /** Creates an unstarted {@value #POLICY_EVALUATE} observation. */
    public Observation policyEvaluate(String toolName) {
        Observation observation = Observation.createNotStarted(POLICY_EVALUATE, registry);
        lowIfPresent(observation, KEY_TOOL, toolName);
        return observation;
    }

    /** Creates an unstarted {@value #BUDGET_CHECK} observation. */
    public Observation budgetCheck(String toolName) {
        Observation observation = Observation.createNotStarted(BUDGET_CHECK, registry);
        lowIfPresent(observation, KEY_TOOL, toolName);
        return observation;
    }

    /** Creates an unstarted {@value #AUDIT_APPEND} observation. */
    public Observation auditAppend(String eventType) {
        Observation observation = Observation.createNotStarted(AUDIT_APPEND, registry);
        lowIfPresent(observation, KEY_EVENT_TYPE, eventType);
        return observation;
    }

    /** Creates an unstarted {@value #UPSTREAM_CALL} observation. */
    public Observation upstreamCall(String upstream, String toolName) {
        Observation observation = Observation.createNotStarted(UPSTREAM_CALL, registry);
        lowIfPresent(observation, KEY_UPSTREAM, upstream);
        lowIfPresent(observation, KEY_TOOL, toolName);
        return observation;
    }

    /** Creates an unstarted {@value #APPROVAL_WAIT} observation for the synchronous HIGH-risk wait loop. */
    public Observation approvalWait(String toolName, UUID approvalId) {
        Observation observation = Observation.createNotStarted(APPROVAL_WAIT, registry);
        lowIfPresent(observation, KEY_TOOL, toolName);
        if (approvalId != null) {
            highIfPresent(observation, KEY_APPROVAL_ID, approvalId.toString());
        }
        return observation;
    }

    /** Creates an unstarted {@value #APPROVAL_DECIDE} observation for human approve/reject actions. */
    public Observation approvalDecide(UUID approvalId, String decision) {
        Observation observation = Observation.createNotStarted(APPROVAL_DECIDE, registry);
        lowIfPresent(observation, KEY_DECISION, decision);
        if (approvalId != null) {
            highIfPresent(observation, KEY_APPROVAL_ID, approvalId.toString());
        }
        return observation;
    }

    /** Adds a low-cardinality key value when {@code value} is non-null and non-blank. */
    public static void lowIfPresent(Observation observation, String key, String value) {
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(key, "key");
        if (value != null && !value.isBlank()) {
            observation.lowCardinalityKeyValue(key, value);
        }
    }

    /** Adds a high-cardinality key value when {@code value} is non-null and non-blank. */
    public static void highIfPresent(Observation observation, String key, String value) {
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(key, "key");
        if (value != null && !value.isBlank()) {
            observation.highCardinalityKeyValue(key, value);
        }
    }
}
