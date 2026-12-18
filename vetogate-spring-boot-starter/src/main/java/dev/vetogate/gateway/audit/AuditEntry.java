package dev.vetogate.gateway.audit;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.security.CallerContext;

/**
 * Input payload for appending a new event to {@link AuditLog}.
 * <p>
 * Raw tool argument values must never be placed in {@code details}; only {@code argsHash} is recorded.
 */
public record AuditEntry(
        String eventType,
        String agentId,
        String onBehalfOf,
        String sessionId,
        String correlationId,
        String tool,
        String argsHash,
        String decision,
        String risk,
        String ruleId,
        String policyVersion,
        UUID approvalId,
        String actor,
        Map<String, Object> details) {

    public AuditEntry {
        Objects.requireNonNull(eventType, "eventType");
        if (eventType.isBlank()) {
            throw new IllegalArgumentException("eventType must not be blank");
        }
        details = details == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    /** Creates a new builder for the given audit event type. */
    public static Builder builder(String eventType) {
        return new Builder(eventType);
    }

    /** Creates a builder pre-populated with identity fields from a {@link CallerContext}. */
    public static Builder fromCaller(String eventType, CallerContext caller) {
        return new Builder(eventType).caller(caller);
    }

    /** Creates a builder pre-populated with identity and policy fields from an {@link Approval}. */
    public static Builder fromApproval(String eventType, Approval approval) {
        Objects.requireNonNull(approval, "approval");
        Builder builder = new Builder(eventType)
                .agentId(approval.agentId())
                .onBehalfOf(approval.onBehalfOf())
                .sessionId(approval.sessionId())
                .correlationId(approval.correlationId())
                .tool(approval.tool())
                .ruleId(approval.ruleId())
                .policyVersion(approval.policyVersion())
                .approvalId(approval.id());
        if (approval.tenantId() != null) {
            builder.detail("tenant", approval.tenantId());
        }
        return builder;
    }

    /** Fluent builder for {@link AuditEntry}. */
    public static final class Builder {

        private final String eventType;

        private String agentId;

        private String onBehalfOf;

        private String sessionId;

        private String correlationId;

        private String tool;

        private String argsHash;

        private String decision;

        private String risk;

        private String ruleId;

        private String policyVersion;

        private UUID approvalId;

        private String actor;

        private final Map<String, Object> details = new LinkedHashMap<>();

        private Builder(String eventType) {
            this.eventType = Objects.requireNonNull(eventType, "eventType");
        }

        public Builder caller(CallerContext caller) {
            if (caller != null) {
                this.agentId = caller.agentId();
                this.onBehalfOf = caller.onBehalfOf();
                this.sessionId = caller.sessionId();
                this.correlationId = caller.correlationId();
                if (caller.tenantId() != null) {
                    this.details.put("tenant", caller.tenantId());
                }
            }
            return this;
        }

        public Builder agentId(String agentId) {
            this.agentId = agentId;
            return this;
        }

        public Builder onBehalfOf(String onBehalfOf) {
            this.onBehalfOf = onBehalfOf;
            return this;
        }

        public Builder sessionId(String sessionId) {
            this.sessionId = sessionId;
            return this;
        }

        public Builder correlationId(String correlationId) {
            this.correlationId = correlationId;
            return this;
        }

        public Builder tool(String tool) {
            this.tool = tool;
            return this;
        }

        public Builder argsHash(String argsHash) {
            this.argsHash = argsHash;
            return this;
        }

        public Builder decision(String decision) {
            this.decision = decision;
            return this;
        }

        public Builder risk(String risk) {
            this.risk = risk;
            return this;
        }

        public Builder ruleId(String ruleId) {
            this.ruleId = ruleId;
            return this;
        }

        public Builder policyVersion(String policyVersion) {
            this.policyVersion = policyVersion;
            return this;
        }

        public Builder approvalId(UUID approvalId) {
            this.approvalId = approvalId;
            return this;
        }

        public Builder actor(String actor) {
            this.actor = actor;
            return this;
        }

        public Builder detail(String key, Object value) {
            Objects.requireNonNull(key, "key");
            if (value != null) {
                this.details.put(key, value);
            }
            return this;
        }

        public Builder details(Map<String, Object> values) {
            if (values != null) {
                values.forEach((k, v) -> {
                    if (k != null && v != null) {
                        this.details.put(k, v);
                    }
                });
            }
            return this;
        }

        public AuditEntry build() {
            return new AuditEntry(
                    eventType,
                    agentId,
                    onBehalfOf,
                    sessionId,
                    correlationId,
                    tool,
                    argsHash,
                    decision,
                    risk,
                    ruleId,
                    policyVersion,
                    approvalId,
                    actor,
                    details);
        }
    }
}
