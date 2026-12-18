package dev.vetogate.gateway.slack;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * HTTP client for Slack's {@code chat.postMessage} Web API and interaction {@code response_url} callbacks.
 * <p>
 * Outgoing calls use 5-second connect and request timeouts and run asynchronously on virtual threads.
 * {@code response_url} destinations are restricted to {@code https://hooks.slack.com} or the configured
 * {@code vetogate.slack.api-base-url} origin to prevent SSRF. Secrets are never logged.
 */
@Component
@ConditionalOnProperty(prefix = "vetogate.slack", name = "enabled", havingValue = "true")
public class SlackClient {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final String SLACK_HOOKS_HOST = "hooks.slack.com";

    private static final Logger log = LoggerFactory.getLogger(SlackClient.class);

    private final SlackProperties properties;

    private final JsonMapper jsonMapper;

    private final HttpClient httpClient;

    private final String allowedApiScheme;

    private final String allowedApiHost;

    private final int allowedApiPort;

    public SlackClient(SlackProperties properties, JsonMapper jsonMapper) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        URI apiUri = URI.create(properties.normalizedApiBaseUrl());
        this.allowedApiScheme = apiUri.getScheme().toLowerCase(Locale.ROOT);
        this.allowedApiHost = apiUri.getHost().toLowerCase(Locale.ROOT);
        this.allowedApiPort = effectivePort(this.allowedApiScheme, apiUri.getPort());
    }

    /** Posts a JSON message payload to Slack's {@code chat.postMessage} API on a virtual thread. */
    public void postMessageAsync(Map<String, Object> payload) {
        Objects.requireNonNull(payload, "payload");
        Thread.startVirtualThread(() -> postMessage(payload));
    }

    /** Synchronous {@code chat.postMessage} delivery; failures are logged at WARN level without secrets. */
    void postMessage(Map<String, Object> payload) {
        String url = properties.normalizedApiBaseUrl() + "/chat.postMessage";
        try {
            byte[] body = jsonMapper.writeValueAsBytes(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "Bearer " + properties.botToken())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Slack chat.postMessage returned non-2xx HTTP status: status={} url={}",
                        response.statusCode(), url);
                return;
            }
            checkSlackApiOk("chat.postMessage", response.body());
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Slack chat.postMessage interrupted: url={}", url);
        }
        catch (Exception e) {
            log.warn("Failed to deliver Slack chat.postMessage: url={} error={}", url, e.toString());
        }
    }

    /**
     * Posts a JSON update or ephemeral reply to a Slack {@code response_url} on a virtual thread.
     * <p>
     * Untrusted URLs are rejected immediately with a WARN log and no outgoing request is made.
     */
    public void postResponseAsync(String responseUrl, Map<String, Object> payload) {
        Objects.requireNonNull(payload, "payload");
        if (!isAllowedResponseUrl(responseUrl)) {
            log.warn("Ignoring untrusted Slack response_url: url={}", responseUrl);
            return;
        }
        Thread.startVirtualThread(() -> postResponse(responseUrl, payload));
    }

    /** Synchronous {@code response_url} delivery; untrusted URLs are ignored with a WARN log. */
    void postResponse(String responseUrl, Map<String, Object> payload) {
        if (!isAllowedResponseUrl(responseUrl)) {
            log.warn("Ignoring untrusted Slack response_url: url={}", responseUrl);
            return;
        }
        String trimmedUrl = responseUrl.trim();
        try {
            byte[] body = jsonMapper.writeValueAsBytes(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(trimmedUrl))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Slack response_url returned non-2xx HTTP status: status={} url={}",
                        response.statusCode(), trimmedUrl);
                return;
            }
            checkSlackApiOk("response_url", response.body());
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Slack response_url delivery interrupted: url={}", trimmedUrl);
        }
        catch (Exception e) {
            log.warn("Failed to deliver Slack response_url update: url={} error={}", trimmedUrl, e.toString());
        }
    }

    /**
     * Returns {@code true} only when {@code responseUrl} is an {@code https} URL on
     * {@code hooks.slack.com} or matches the configured {@code vetogate.slack.api-base-url} origin.
     */
    boolean isAllowedResponseUrl(String responseUrl) {
        if (responseUrl == null || responseUrl.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(responseUrl.trim());
        }
        catch (IllegalArgumentException e) {
            return false;
        }
        if (!uri.isAbsolute() || uri.isOpaque() || uri.getUserInfo() != null) {
            return false;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || host.isBlank()) {
            return false;
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        int effectivePort = effectivePort(normalizedScheme, uri.getPort());
        if (effectivePort == -1) {
            return false;
        }
        if ("https".equals(normalizedScheme)
                && SLACK_HOOKS_HOST.equals(normalizedHost)
                && effectivePort == 443) {
            return true;
        }
        return normalizedScheme.equals(allowedApiScheme)
                && normalizedHost.equals(allowedApiHost)
                && effectivePort == allowedApiPort;
    }

    private void checkSlackApiOk(String operation, String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return;
        }
        String trimmed = responseBody.trim();
        if (!trimmed.startsWith("{")) {
            return;
        }
        try {
            JsonNode tree = jsonMapper.readTree(trimmed);
            JsonNode okNode = tree.get("ok");
            if (okNode != null && okNode.isBoolean() && !okNode.booleanValue()) {
                String error = tree.path("error").asString("unknown_error");
                log.warn("Slack {} returned ok=false: error={}", operation, error);
            }
        }
        catch (RuntimeException e) {
            log.warn("Failed to parse Slack {} JSON response: error={}", operation, e.toString());
        }
    }

    private static int effectivePort(String scheme, int port) {
        if (port != -1) {
            return port;
        }
        if ("https".equals(scheme)) {
            return 443;
        }
        if ("http".equals(scheme)) {
            return 80;
        }
        return -1;
    }
}
