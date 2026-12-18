package dev.vetogate.gateway.ui;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import dev.vetogate.gateway.security.AgentIdentityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Issues HS256 approver tokens for local development only ({@code POST /api/dev/token}).
 * <p>
 * Created only when both {@code vetogate.security.dev-login=true} and
 * {@code vetogate.security.dev-hmac-secret} are configured. Issued tokens are validated by
 * the gateway's {@code vetogateJwtDecoder}; because they also carry the agent claim ({@code sub}
 * or custom claim), they can be used against {@code /mcp} in local development. Must remain
 * disabled in production.
 */
@RestController
@RequestMapping("/api/dev/token")
@Conditional(DevLoginEnabledCondition.class)
public class DevTokenController {

    private static final Logger log = LoggerFactory.getLogger(DevTokenController.class);

    private static final int MIN_DEV_SECRET_BYTES = 32;

    private static final Duration TOKEN_TTL = Duration.ofHours(1);

    private static final String APPROVE_SCOPE = "vetogate:approve";

    private static final String ADMIN_SCOPE = "vetogate:approve vetogate:admin vetogate:audit";

    private static final Pattern SUBJECT_PATTERN = Pattern.compile("^[A-Za-z0-9._@-]{1,64}$");

    private final JwtEncoder encoder;

    private final String audience;

    private final String agentClaim;

    private final Clock clock;

    public DevTokenController(AgentIdentityProperties properties, Optional<Clock> clock) {
        byte[] secret = properties.devHmacSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_DEV_SECRET_BYTES) {
            throw new IllegalStateException("vetogate.security.dev-hmac-secret must be at least "
                    + MIN_DEV_SECRET_BYTES + " bytes");
        }
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(secret, "HmacSHA256")));
        this.audience = properties.devAudience();
        this.agentClaim = properties.claims().agent();
        this.clock = clock.orElse(Clock.systemUTC());
        log.warn("Dev login is enabled; disable it in production");
    }

    /** Issues an HS256 approver token valid for 1 hour for the given {@code subject}. */
    @PostMapping
    public DevTokenResponse issue(@RequestBody(required = false) DevTokenRequest request) {
        String subject = request == null ? null : request.subject();
        if (subject == null || !SUBJECT_PATTERN.matcher(subject).matches()) {
            throw new InvalidSubjectException(
                    "Invalid username: 1-64 characters; only letters, digits, '.', '_', '@', or '-'");
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = now.plus(TOKEN_TTL);
        String scope = Boolean.TRUE.equals(request.admin()) ? ADMIN_SCOPE : APPROVE_SCOPE;
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .subject(subject)
                .audience(List.of(audience))
                .claim("scope", scope)
                .issuedAt(now)
                .expiresAt(expiresAt);
        if (!"sub".equals(agentClaim)) {
            claims.claim(agentClaim, subject);
        }

        String token = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
        return new DevTokenResponse(token, expiresAt);
    }

    @ExceptionHandler(InvalidSubjectException.class)
    public ProblemDetail handleInvalidSubject(InvalidSubjectException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid username", e.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request body",
                "Request body is not a valid JSON object");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return body;
    }

    /** Dev token request body (adds admin and audit scopes when {@code admin=true}). */
    public record DevTokenRequest(String subject, Boolean admin) {
    }

    /** Issued dev token response. */
    public record DevTokenResponse(String token, Instant expiresAt) {
    }

    private static final class InvalidSubjectException extends RuntimeException {

        private InvalidSubjectException(String message) {
            super(message);
        }
    }
}
