package dev.vetogate.gateway.slack;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Slack human-in-the-loop approval settings ({@code vetogate.slack}).
 *
 * @param enabled          enables Slack approval notifications and interactivity webhook handling
 * @param botToken         Slack bot OAuth token ({@code xoxb-...}) used for {@code chat.postMessage}
 * @param signingSecret    Slack app signing secret used to verify incoming {@code X-Slack-Signature} headers
 * @param channel          Slack channel ID where pending approval messages are posted
 * @param apiBaseUrl       base URL of the Slack Web API (defaults to {@code https://slack.com/api})
 * @param maxClockSkew     maximum allowed timestamp drift when verifying Slack interaction requests
 * @param includeArguments whether to include tool arguments as a JSON code block in Slack messages
 * @param approvers        mapping from Slack user IDs to Vetogate approver names (e.g. {@code U024BE7LH: mehmet})
 */
@ConfigurationProperties("vetogate.slack")
public record SlackProperties(
        @DefaultValue("false") boolean enabled,
        String botToken,
        String signingSecret,
        String channel,
        @DefaultValue(DEFAULT_API_BASE_URL) String apiBaseUrl,
        @DefaultValue("5m") Duration maxClockSkew,
        @DefaultValue("false") boolean includeArguments,
        Map<String, String> approvers) {

    /** Default Slack Web API base URL. */
    public static final String DEFAULT_API_BASE_URL = "https://slack.com/api";

    /** Default maximum allowed clock skew for Slack request signature verification. */
    public static final Duration DEFAULT_MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    public SlackProperties {
        apiBaseUrl = apiBaseUrl == null ? DEFAULT_API_BASE_URL : apiBaseUrl.trim();
        if (!enabled && apiBaseUrl.isBlank()) {
            apiBaseUrl = DEFAULT_API_BASE_URL;
        }
        maxClockSkew = maxClockSkew == null ? DEFAULT_MAX_CLOCK_SKEW : maxClockSkew;
        if (maxClockSkew.isZero() || maxClockSkew.isNegative()) {
            throw new IllegalArgumentException("vetogate.slack.max-clock-skew must be positive");
        }
        if (approvers == null) {
            approvers = Map.of();
        }
        else {
            Map<String, String> normalized = new LinkedHashMap<>();
            approvers.forEach((slackUserId, approverName) -> {
                String key = slackUserId == null ? "" : slackUserId.trim();
                String value = approverName == null ? "" : approverName.trim();
                if (enabled && (key.isEmpty() || value.isEmpty())) {
                    throw new IllegalArgumentException(
                            "vetogate.slack.approvers entries must have non-blank Slack user IDs and approver names");
                }
                if (enabled && value.contains(":")) {
                    int colon = value.indexOf(':');
                    String tenantPart = value.substring(0, colon).trim();
                    String approverPart = value.substring(colon + 1).trim();
                    if (tenantPart.isEmpty() || approverPart.isEmpty()) {
                        throw new IllegalArgumentException(
                                "vetogate.slack.approvers entries using '<tenant>:<approver>' must have non-blank tenant and approver");
                    }
                }
                if (!key.isEmpty() && !value.isEmpty()) {
                    normalized.put(key, value);
                }
            });
            approvers = Collections.unmodifiableMap(normalized);
        }
        if (enabled) {
            if (botToken == null || botToken.isBlank()) {
                throw new IllegalArgumentException(
                        "vetogate.slack.bot-token must not be blank when vetogate.slack.enabled=true");
            }
            botToken = botToken.trim();
            if (signingSecret == null || signingSecret.isBlank()) {
                throw new IllegalArgumentException(
                        "vetogate.slack.signing-secret must not be blank when vetogate.slack.enabled=true");
            }
            signingSecret = signingSecret.trim();
            if (channel == null || channel.isBlank()) {
                throw new IllegalArgumentException(
                        "vetogate.slack.channel must not be blank when vetogate.slack.enabled=true");
            }
            channel = channel.trim();
            if (approvers.isEmpty()) {
                throw new IllegalArgumentException(
                        "vetogate.slack.approvers must not be empty when vetogate.slack.enabled=true");
            }
            validateApiBaseUrl(apiBaseUrl);
        }
    }

    /** Returns the configured Slack API base URL without trailing slashes. */
    public String normalizedApiBaseUrl() {
        String value = apiBaseUrl;
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    /** Resolves the Vetogate approver name mapped to the given Slack user ID, if present. */
    public Optional<String> resolveApprover(String slackUserId) {
        if (slackUserId == null || slackUserId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(approvers.get(slackUserId));
    }

    /**
     * Resolves the parsed approver binding ({@code <tenant>:<approver>} or plain {@code <approver>})
     * mapped to the given Slack user ID.
     */
    public Optional<ApproverBinding> resolveApproverBinding(String slackUserId) {
        return resolveApprover(slackUserId).map(SlackProperties::parseApproverBinding);
    }

    private static ApproverBinding parseApproverBinding(String raw) {
        int colon = raw.indexOf(':');
        if (colon < 0) {
            return new ApproverBinding(null, raw);
        }
        String tenantPart = raw.substring(0, colon).trim();
        String approverPart = raw.substring(colon + 1).trim();
        return new ApproverBinding(tenantPart.isEmpty() ? null : tenantPart, approverPart);
    }

    /**
     * Parsed Slack approver entry.
     *
     * @param tenantId optional tenant ID prefix from {@code <tenant>:<approver>}, or {@code null} when unscoped
     * @param approver Vetogate approver identity name
     */
    public record ApproverBinding(String tenantId, String approver) {

        public ApproverBinding {
            Objects.requireNonNull(approver, "approver");
        }
    }

    @Override
    public String toString() {
        return "SlackProperties["
                + "enabled=" + enabled
                + ", botToken=" + (botToken == null || botToken.isBlank() ? "<unset>" : "[REDACTED]")
                + ", signingSecret=" + (signingSecret == null || signingSecret.isBlank() ? "<unset>" : "[REDACTED]")
                + ", channel=" + channel
                + ", apiBaseUrl=" + apiBaseUrl
                + ", maxClockSkew=" + maxClockSkew
                + ", includeArguments=" + includeArguments
                + ", approvers=" + approvers.size() + " mapped"
                + "]";
    }

    private static void validateApiBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(
                    "vetogate.slack.api-base-url must be an absolute http or https URL when vetogate.slack.enabled=true");
        }
        URI uri;
        try {
            uri = URI.create(value);
        }
        catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "vetogate.slack.api-base-url must be a valid absolute http or https URL: " + value, e);
        }
        String scheme = uri.getScheme();
        if (!uri.isAbsolute()
                || uri.isOpaque()
                || scheme == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                || uri.getHost() == null
                || uri.getHost().isBlank()) {
            throw new IllegalArgumentException(
                    "vetogate.slack.api-base-url must be an absolute http or https URL with a host: " + value);
        }
    }
}
