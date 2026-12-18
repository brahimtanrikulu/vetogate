package dev.vetogate.gateway.slack;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Verifies Slack v0 HMAC-SHA256 request signatures ({@code X-Slack-Signature}) and timestamps
 * ({@code X-Slack-Request-Timestamp}) against the configured signing secret and clock skew limit.
 */
@Component
@ConditionalOnProperty(prefix = "vetogate.slack", name = "enabled", havingValue = "true")
public class SlackSignatureVerifier {

    /** Slack HTTP header carrying the Unix epoch timestamp in seconds. */
    public static final String TIMESTAMP_HEADER = "X-Slack-Request-Timestamp";

    /** Slack HTTP header carrying the {@code v0=<hex>} HMAC-SHA256 signature. */
    public static final String SIGNATURE_HEADER = "X-Slack-Signature";

    private static final String VERSION_PREFIX = "v0=";

    private final String signingSecret;

    private final Duration maxClockSkew;

    private final Clock clock;

    public SlackSignatureVerifier(SlackProperties properties, Optional<Clock> clock) {
        Objects.requireNonNull(properties, "properties");
        if (properties.signingSecret() == null || properties.signingSecret().isBlank()) {
            throw new IllegalArgumentException("Slack signing secret must not be blank");
        }
        this.signingSecret = properties.signingSecret();
        this.maxClockSkew = properties.maxClockSkew();
        this.clock = clock == null ? Clock.systemUTC() : clock.orElse(Clock.systemUTC());
    }

    /**
     * Verifies the Slack v0 signature over the exact raw request body bytes.
     *
     * @return {@code true} only if headers are present, timestamp is a valid epoch second within
     *         {@code maxClockSkew}, and the HMAC-SHA256 signature matches in constant time
     */
    public boolean verify(String timestampHeader, String signatureHeader, byte[] rawBody) {
        if (timestampHeader == null || timestampHeader.isBlank()
                || signatureHeader == null || signatureHeader.isBlank()
                || !signatureHeader.startsWith(VERSION_PREFIX)
                || rawBody == null) {
            return false;
        }
        long epochSeconds;
        try {
            epochSeconds = Long.parseLong(timestampHeader);
        }
        catch (NumberFormatException e) {
            return false;
        }
        if (epochSeconds < 0) {
            return false;
        }
        Instant requestInstant;
        try {
            requestInstant = Instant.ofEpochSecond(epochSeconds);
        }
        catch (DateTimeException e) {
            return false;
        }
        Duration skew = Duration.between(requestInstant, clock.instant()).abs();
        if (skew.compareTo(maxClockSkew) > 0) {
            return false;
        }

        String expected = sign(signingSecret, timestampHeader, rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signatureHeader.getBytes(StandardCharsets.UTF_8));
    }

    /** Computes the Slack v0 signature header value ({@code v0=<lowercase-hex>}). */
    public static String sign(String signingSecret, String timestamp, byte[] rawBody) {
        Objects.requireNonNull(signingSecret, "signingSecret");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(rawBody, "rawBody");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(("v0:" + timestamp + ":").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return VERSION_PREFIX + HexFormat.of().formatHex(mac.doFinal());
        }
        catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Unable to compute Slack HMAC-SHA256 signature", e);
        }
    }
}
