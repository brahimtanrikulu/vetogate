package dev.vetogate.gateway.policy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure Java {@link PolicyDecider} backed by Open Policy Agent (OPA) over its REST Data API.
 * <p>
 * Sends {@code POST {url}/v1/data/{decisionPath}} for tool call decisions and
 * {@code POST {url}/v1/data/{visiblePath}} for catalog visibility. Any communication, timeout,
 * HTTP status, or response schema problem fails closed ({@link Effect#DENY} with {@link Risk#HIGH}
 * for {@link #evaluate}, {@code false} for {@link #isVisible}) and logs a warning without tool
 * arguments.
 */
public class OpaPolicyDecider implements PolicyDecider {

    private static final String VERSION_PREFIX = "opa:";

    private static final Logger log = LoggerFactory.getLogger(OpaPolicyDecider.class);

    private final URI decisionUri;

    private final URI visibleUri;

    private final Duration timeout;

    private final String defaultPolicyVersion;

    private final Map<String, String> pins;

    private final JsonMapper jsonMapper;

    private final HttpClient httpClient;

    public OpaPolicyDecider(PolicyProperties.Opa opa, Map<String, String> pins, JsonMapper jsonMapper) {
        Objects.requireNonNull(opa, "opa");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        String baseUrl = opa.normalizedUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("vetogate.policy.opa.url must be configured for OPA mode");
        }
        this.decisionUri = URI.create(baseUrl + "/v1/data/" + opa.decisionPath());
        this.visibleUri = URI.create(baseUrl + "/v1/data/" + opa.visiblePath());
        this.timeout = opa.timeout();
        this.defaultPolicyVersion = formatPolicyVersion(opa.versionLabel());
        this.pins = (pins == null || pins.isEmpty())
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(pins));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public String policyVersion() {
        return defaultPolicyVersion;
    }

    @Override
    public Map<String, String> pins() {
        return pins;
    }

    @Override
    public Decision evaluate(
            CallerContext caller,
            String toolName,
            Map<String, Object> arguments,
            McpSchema.ToolAnnotations annotations,
            Risk pinFloor) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");
        Risk effectivePinFloor = pinFloor == null ? Risk.LOW : pinFloor;

        EvaluateInput input = new EvaluateInput(
                CallerInput.from(caller),
                toolName,
                arguments == null ? Map.of() : arguments,
                AnnotationsInput.from(annotations),
                effectivePinFloor.name());

        byte[] requestBody;
        try {
            requestBody = jsonMapper.writeValueAsBytes(new OpaRequest<>(input));
        }
        catch (JacksonException e) {
            log.warn("OPA decision request serialization failed: tool={} agent={} correlation={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), e.getClass().getSimpleName());
            return failClosed("request serialization error");
        }

        HttpResponse<String> response;
        try {
            response = post(decisionUri, requestBody);
        }
        catch (HttpTimeoutException e) {
            log.warn("OPA decision request timed out: tool={} agent={} correlation={} uri={} timeout={}",
                    toolName, caller.agentId(), caller.correlationId(), decisionUri, timeout);
            return failClosed("timeout");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("OPA decision request interrupted: tool={} agent={} correlation={} uri={}",
                    toolName, caller.agentId(), caller.correlationId(), decisionUri);
            return failClosed("interrupted");
        }
        catch (IOException e) {
            log.warn("OPA decision request failed: tool={} agent={} correlation={} uri={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), decisionUri, e.getClass().getSimpleName());
            return failClosed("connection error");
        }
        catch (RuntimeException e) {
            log.warn("Unexpected error querying OPA decision endpoint: tool={} agent={} correlation={} uri={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), decisionUri, e.getClass().getSimpleName());
            return failClosed("client error");
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.warn("OPA decision endpoint returned HTTP {}: tool={} agent={} correlation={} uri={}",
                    status, toolName, caller.agentId(), caller.correlationId(), decisionUri);
            return failClosed("HTTP " + status);
        }

        return parseDecision(response.body(), caller, toolName, effectivePinFloor);
    }

    @Override
    public boolean isVisible(CallerContext caller, String toolName) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(toolName, "toolName");

        VisibleInput input = new VisibleInput(CallerInput.from(caller), toolName);
        byte[] requestBody;
        try {
            requestBody = jsonMapper.writeValueAsBytes(new OpaRequest<>(input));
        }
        catch (JacksonException e) {
            log.warn("OPA visibility request serialization failed: tool={} agent={} correlation={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), e.getClass().getSimpleName());
            return false;
        }

        HttpResponse<String> response;
        try {
            response = post(visibleUri, requestBody);
        }
        catch (HttpTimeoutException e) {
            log.warn("OPA visibility request timed out: tool={} agent={} correlation={} uri={} timeout={}",
                    toolName, caller.agentId(), caller.correlationId(), visibleUri, timeout);
            return false;
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("OPA visibility request interrupted: tool={} agent={} correlation={} uri={}",
                    toolName, caller.agentId(), caller.correlationId(), visibleUri);
            return false;
        }
        catch (IOException e) {
            log.warn("OPA visibility request failed: tool={} agent={} correlation={} uri={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), visibleUri, e.getClass().getSimpleName());
            return false;
        }
        catch (RuntimeException e) {
            log.warn("Unexpected error querying OPA visibility endpoint: tool={} agent={} correlation={} uri={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), visibleUri, e.getClass().getSimpleName());
            return false;
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.warn("OPA visibility endpoint returned HTTP {}: tool={} agent={} correlation={} uri={}",
                    status, toolName, caller.agentId(), caller.correlationId(), visibleUri);
            return false;
        }

        JsonNode root;
        try {
            root = jsonMapper.readTree(response.body());
        }
        catch (JacksonException e) {
            log.warn("OPA visibility endpoint returned malformed JSON: tool={} agent={} correlation={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), e.getClass().getSimpleName());
            return false;
        }
        if (root == null || !root.isObject()) {
            log.warn("OPA visibility response is not a JSON object: tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return false;
        }
        JsonNode result = root.get("result");
        if (result == null || result.isNull()) {
            return false;
        }
        if (!result.isBoolean()) {
            log.warn("OPA visibility response 'result' is not a boolean: tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return false;
        }
        return result.booleanValue();
    }

    private HttpResponse<String> post(URI uri, byte[] body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private Decision parseDecision(
            String responseBody,
            CallerContext caller,
            String toolName,
            Risk effectivePinFloor) {
        JsonNode root;
        try {
            root = jsonMapper.readTree(responseBody);
        }
        catch (JacksonException e) {
            log.warn("OPA decision endpoint returned malformed JSON: tool={} agent={} correlation={} error={}",
                    toolName, caller.agentId(), caller.correlationId(), e.getClass().getSimpleName());
            return failClosed("malformed JSON");
        }
        if (root == null || !root.isObject()) {
            log.warn("OPA decision response is not a JSON object: tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return failClosed("response is not a JSON object");
        }
        JsonNode result = root.get("result");
        if (result == null || result.isNull()) {
            log.warn("OPA decision undefined (missing result): tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return failClosed("undefined decision");
        }
        if (!result.isObject()) {
            log.warn("OPA decision 'result' is not a JSON object: tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return failClosed("result is not a JSON object");
        }

        JsonNode effectNode = result.get("effect");
        if (effectNode == null || !effectNode.isString()) {
            log.warn("OPA decision missing or non-string 'effect': tool={} agent={} correlation={}",
                    toolName, caller.agentId(), caller.correlationId());
            return failClosed("missing or invalid effect");
        }
        Effect effect = parseEffect(effectNode.asString());
        if (effect == null) {
            log.warn("OPA decision returned unknown effect '{}': tool={} agent={} correlation={}",
                    effectNode.asString(), toolName, caller.agentId(), caller.correlationId());
            return failClosed("unknown effect");
        }

        Risk parsedRisk = null;
        JsonNode riskNode = result.get("risk");
        if (riskNode != null && !riskNode.isNull()) {
            if (!riskNode.isString()) {
                log.warn("OPA decision returned non-string 'risk': tool={} agent={} correlation={}",
                        toolName, caller.agentId(), caller.correlationId());
                return failClosed("invalid risk");
            }
            parsedRisk = parseRisk(riskNode.asString());
            if (parsedRisk == null) {
                log.warn("OPA decision returned unknown risk '{}': tool={} agent={} correlation={}",
                        riskNode.asString(), toolName, caller.agentId(), caller.correlationId());
                return failClosed("unknown risk");
            }
        }

        JsonNode ruleIdNode = result.get("rule_id");
        String ruleId = null;
        if (ruleIdNode != null && !ruleIdNode.isNull()) {
            if (!ruleIdNode.isString()) {
                log.warn("OPA decision returned non-string 'rule_id': tool={} agent={} correlation={}",
                        toolName, caller.agentId(), caller.correlationId());
                return failClosed("invalid rule_id");
            }
            String rawRuleId = ruleIdNode.asString();
            ruleId = rawRuleId.isBlank() ? null : rawRuleId;
        }

        JsonNode reasonNode = result.get("reason");
        String reason = null;
        if (reasonNode != null && !reasonNode.isNull()) {
            if (!reasonNode.isString()) {
                log.warn("OPA decision returned non-string 'reason': tool={} agent={} correlation={}",
                        toolName, caller.agentId(), caller.correlationId());
                return failClosed("invalid reason");
            }
            String rawReason = reasonNode.asString();
            reason = rawReason.isBlank() ? null : rawReason;
        }

        JsonNode versionNode = result.get("policy_version");
        String resolvedPolicyVersion = defaultPolicyVersion;
        if (versionNode != null && !versionNode.isNull()) {
            if (!versionNode.isString()) {
                log.warn("OPA decision returned non-string 'policy_version': tool={} agent={} correlation={}",
                        toolName, caller.agentId(), caller.correlationId());
                return failClosed("invalid policy_version");
            }
            String rawVersion = versionNode.asString().trim();
            if (!rawVersion.isEmpty()) {
                resolvedPolicyVersion = formatPolicyVersion(rawVersion);
            }
        }

        if (effect == Effect.DENY) {
            String effectiveReason = reason != null
                    ? reason
                    : (ruleId != null ? "Denied by OPA rule: " + ruleId : "Denied by OPA policy");
            return new Decision(Effect.DENY, Risk.HIGH, ruleId, effectiveReason, resolvedPolicyVersion);
        }

        Risk baseRisk = parsedRisk != null ? parsedRisk : Risk.MEDIUM;
        Risk effectiveRisk = Risk.max(baseRisk, effectivePinFloor);
        String effectiveReason = reason != null
                ? reason
                : (ruleId != null ? "Allowed by OPA rule: " + ruleId : "Allowed by OPA policy");
        return new Decision(Effect.ALLOW, effectiveRisk, ruleId, effectiveReason, resolvedPolicyVersion);
    }

    private Decision failClosed(String shortCause) {
        return new Decision(
                Effect.DENY,
                Risk.HIGH,
                null,
                "OPA decision unavailable: " + shortCause,
                defaultPolicyVersion);
    }

    private static Effect parseEffect(String raw) {
        return switch (raw) {
            case "allow" -> Effect.ALLOW;
            case "deny" -> Effect.DENY;
            default -> null;
        };
    }

    private static Risk parseRisk(String raw) {
        return switch (raw) {
            case "LOW" -> Risk.LOW;
            case "MEDIUM" -> Risk.MEDIUM;
            case "HIGH" -> Risk.HIGH;
            default -> null;
        };
    }

    private static String formatPolicyVersion(String label) {
        return label.startsWith(VERSION_PREFIX) ? label : VERSION_PREFIX + label;
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    private record OpaRequest<T>(@JsonProperty("input") T input) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    private record CallerInput(
            @JsonProperty("agent_id") String agentId,
            @JsonProperty("on_behalf_of") String onBehalfOf,
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("correlation_id") String correlationId) {

        static CallerInput from(CallerContext caller) {
            return new CallerInput(
                    caller.agentId(),
                    caller.onBehalfOf(),
                    caller.sessionId(),
                    caller.correlationId());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    private record AnnotationsInput(
            @JsonProperty("read_only") Boolean readOnly,
            @JsonProperty("destructive") Boolean destructive,
            @JsonProperty("idempotent") Boolean idempotent,
            @JsonProperty("open_world") Boolean openWorld) {

        static AnnotationsInput from(McpSchema.ToolAnnotations annotations) {
            if (annotations == null) {
                return new AnnotationsInput(null, null, null, null);
            }
            return new AnnotationsInput(
                    annotations.readOnlyHint(),
                    annotations.destructiveHint(),
                    annotations.idempotentHint(),
                    annotations.openWorldHint());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    private record EvaluateInput(
            @JsonProperty("caller") CallerInput caller,
            @JsonProperty("tool") String tool,
            @JsonProperty("arguments") Map<String, Object> arguments,
            @JsonProperty("annotations") AnnotationsInput annotations,
            @JsonProperty("pin_floor") String pinFloor) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    private record VisibleInput(
            @JsonProperty("caller") CallerInput caller,
            @JsonProperty("tool") String tool) {
    }
}
