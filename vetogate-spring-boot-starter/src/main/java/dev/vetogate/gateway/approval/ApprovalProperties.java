package dev.vetogate.gateway.approval;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Human-in-the-loop (HITL) approval settings ({@code vetogate.approval}).
 *
 * @param ttl                   validity period of a PENDING record
 * @param syncWait              synchronous wait duration on the initial call (at most 60s)
 * @param expiryCheck           interval for marking expired records and stuck executions
 * @param uiBaseUrl             base URL of the approval UI (included in agent responses and webhooks)
 * @param webhookUrl            if set, URL receiving a JSON POST when a PENDING approval is created
 * @param webhookSecret         if set, webhook payload is signed with HMAC-SHA256
 * @param stuckExecutionTimeout duration after which a {@code RUNNING} execution is marked {@code UNKNOWN}
 */
@ConfigurationProperties("vetogate.approval")
public record ApprovalProperties(
        @DefaultValue("15m") Duration ttl,
        @DefaultValue("30s") Duration syncWait,
        @DefaultValue("30s") Duration expiryCheck,
        @DefaultValue("http://localhost:8080/approvals") String uiBaseUrl,
        String webhookUrl,
        String webhookSecret,
        @DefaultValue("5m") Duration stuckExecutionTimeout) {

    public static final Duration MAX_SYNC_WAIT = Duration.ofSeconds(60);

    public static final Duration DEFAULT_STUCK_EXECUTION_TIMEOUT = Duration.ofMinutes(5);

    @ConstructorBinding
    public ApprovalProperties {
        ttl = ttl == null ? Duration.ofMinutes(15) : ttl;
        syncWait = syncWait == null ? Duration.ofSeconds(30) : syncWait;
        expiryCheck = expiryCheck == null ? Duration.ofSeconds(30) : expiryCheck;
        uiBaseUrl = (uiBaseUrl == null || uiBaseUrl.isBlank()) ? "http://localhost:8080/approvals" : uiBaseUrl.trim();
        stuckExecutionTimeout = stuckExecutionTimeout == null
                ? DEFAULT_STUCK_EXECUTION_TIMEOUT
                : stuckExecutionTimeout;
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("vetogate.approval.ttl must be positive");
        }
        if (syncWait.isNegative() || syncWait.compareTo(MAX_SYNC_WAIT) > 0) {
            throw new IllegalArgumentException("vetogate.approval.sync-wait must be between 0 and 60 seconds");
        }
        if (expiryCheck.isZero() || expiryCheck.isNegative()) {
            throw new IllegalArgumentException("vetogate.approval.expiry-check must be positive");
        }
        if (stuckExecutionTimeout.isZero() || stuckExecutionTimeout.isNegative()) {
            throw new IllegalArgumentException("vetogate.approval.stuck-execution-timeout must be positive");
        }
        if (webhookUrl != null && !webhookUrl.isBlank()) {
            URI uri = URI.create(webhookUrl.trim());
            if (!List.of("http", "https").contains(uri.getScheme())) {
                throw new IllegalArgumentException("vetogate.approval.webhook-url must use http or https");
            }
        }
    }

    /** Convenience constructor using the default {@link #DEFAULT_STUCK_EXECUTION_TIMEOUT} (5 minutes). */
    public ApprovalProperties(
            Duration ttl,
            Duration syncWait,
            Duration expiryCheck,
            String uiBaseUrl,
            String webhookUrl,
            String webhookSecret) {
        this(ttl, syncWait, expiryCheck, uiBaseUrl, webhookUrl, webhookSecret, DEFAULT_STUCK_EXECUTION_TIMEOUT);
    }

    /** Generates the approval URL shown to the user for the given approval record. */
    public String approvalUrl(UUID id) {
        String base = uiBaseUrl.endsWith("/") ? uiBaseUrl.substring(0, uiBaseUrl.length() - 1) : uiBaseUrl;
        return base + "/" + id;
    }
}
