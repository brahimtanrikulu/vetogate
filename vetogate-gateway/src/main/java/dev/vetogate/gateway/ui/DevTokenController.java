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
 * Yalnız yerel geliştirme için HS256 onaycı token'ı üretir ({@code POST /api/dev/token}).
 * <p>
 * Yalnız {@code vetogate.security.dev-login=true} ve {@code vetogate.security.dev-hmac-secret}
 * birlikte tanımlıysa oluşturulur. Üretilen token gateway'in {@code devJwtDecoder} çözücüsüyle
 * doğrulanır; ajan claim'ini ({@code sub} ya da özel claim) de taşıdığı için yerel geliştirmede
 * {@code /mcp} çağrısında da kullanılabilir. Üretimde kesinlikle kapalı tutulmalıdır.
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
            throw new IllegalStateException("vetogate.security.dev-hmac-secret en az " + MIN_DEV_SECRET_BYTES
                    + " bayt olmalı");
        }
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(secret, "HmacSHA256")));
        this.audience = properties.devAudience();
        this.agentClaim = properties.claims().agent();
        this.clock = clock.orElse(Clock.systemUTC());
        log.warn("Geliştirici girişi açık; üretimde kapatın");
    }

    /** Verilen kullanıcı adı ({@code subject}) için 1 saat geçerli HS256 onaycı token'ı döner. */
    @PostMapping
    public DevTokenResponse issue(@RequestBody(required = false) DevTokenRequest request) {
        String subject = request == null ? null : request.subject();
        if (subject == null || !SUBJECT_PATTERN.matcher(subject).matches()) {
            throw new InvalidSubjectException(
                    "Geçersiz kullanıcı adı: 1-64 karakter; yalnız harf, rakam, '.', '_', '@' ya da '-'");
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
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz kullanıcı adı", e.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz istek gövdesi",
                "İstek gövdesi geçerli bir JSON nesnesi değil");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return body;
    }

    /** Geliştirici token isteği gövdesi ({@code admin=true} ise yönetici yetkisi de eklenir). */
    public record DevTokenRequest(String subject, Boolean admin) {
    }

    /** Üretilen geliştirici token yanıtı. */
    public record DevTokenResponse(String token, Instant expiresAt) {
    }

    private static final class InvalidSubjectException extends RuntimeException {

        private InvalidSubjectException(String message) {
            super(message);
        }
    }
}
