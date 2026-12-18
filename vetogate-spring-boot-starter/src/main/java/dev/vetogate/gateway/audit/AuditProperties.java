package dev.vetogate.gateway.audit;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Hash-chained audit log configuration ({@code vetogate.audit}).
 *
 * @param onFailure  fail-closed ({@code deny}) or fail-open ({@code allow}) when a required "before" record fails
 * @param checkpoint periodic chain-head checkpoint settings
 */
@ConfigurationProperties("vetogate.audit")
public record AuditProperties(
        @DefaultValue("deny") AuditFailureMode onFailure,
        @DefaultValue Checkpoint checkpoint) {

    public AuditProperties {
        onFailure = onFailure == null ? AuditFailureMode.DENY : onFailure;
        checkpoint = checkpoint == null ? Checkpoint.defaults() : checkpoint;
    }

    /**
     * Periodic checkpoint file and HMAC signature settings.
     *
     * @param interval delay between scheduled checkpoint writes
     * @param file     optional file path to append JSON-line checkpoints to; blank disables file writes
     * @param secret   optional HMAC-SHA256 secret for signing checkpoints; blank produces unsigned checkpoints
     */
    public record Checkpoint(
            @DefaultValue("1h") Duration interval,
            @DefaultValue("") String file,
            @DefaultValue("") String secret) {

        public static Checkpoint defaults() {
            return new Checkpoint(Duration.ofHours(1), "", "");
        }

        public Checkpoint {
            interval = interval == null ? Duration.ofHours(1) : interval;
            file = file == null ? "" : file.trim();
            secret = secret == null ? "" : secret;
            if (interval.isZero() || interval.isNegative()) {
                throw new IllegalArgumentException("vetogate.audit.checkpoint.interval must be positive");
            }
        }

        /** Returns {@code true} if a checkpoint output file path is configured. */
        public boolean hasFile() {
            return !file.isEmpty();
        }

        /** Returns {@code true} if an HMAC signing secret is configured. */
        public boolean hasSecret() {
            return !secret.isBlank();
        }
    }
}
