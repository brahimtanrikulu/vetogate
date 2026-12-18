package dev.vetogate.gateway.observability;

import java.util.Objects;
import java.util.UUID;

import dev.vetogate.gateway.security.CallerContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Central Micrometer {@link Observation} factory and naming constants for Vetogate.
 * <p>
 * Resolves the host application's {@link ObservationRegistry} when available and falls back to
 * {@link ObservationRegistry#NOOP} so the starter stays independent of OpenTelemetry and Actuator.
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

    private final ObservationRegistry registry;

    @Autowired
    public VetogateObservations(ObjectProvider<ObservationRegistry> registryProvider) {
        this(registryProvider == null
                ? ObservationRegistry.NOOP
                : registryProvider.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    public VetogateObservations(ObservationRegistry registry) {
        this.registry = registry != null ? registry : ObservationRegistry.NOOP;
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
        Observation observation = Observation.createNotStarted(TOOL_CALL, registry);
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
