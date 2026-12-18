package dev.vetogate.gateway.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Issues HS256 tokens signed with the same secret as the test profile ({@code application-test.yml}). */
public final class TestTokens {

    public static final String SECRET = "test-only-hmac-secret-0123456789-abcdef";

    private TestTokens() {
    }

    /** Valid token: agent {@code agentId}, user {@code ayse}, valid for 5 minutes. */
    public static String agent(String agentId) {
        return agent(agentId, "ayse");
    }

    /** Valid agent token; omits the {@code on_behalf_of} claim when {@code onBehalfOf} is {@code null}. */
    public static String agent(String agentId, String onBehalfOf) {
        return token(SECRET, claims -> {
            claims.subject(agentId);
            if (onBehalfOf != null) {
                claims.claim("on_behalf_of", onBehalfOf);
            }
        });
    }

    /** Approver token: {@code scope: vetogate:approve}, {@code aud: vetogate}. */
    public static String approver(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:approve"));
    }

    /** Admin token: {@code scope: vetogate:admin}, {@code aud: vetogate}. */
    public static String admin(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:admin"));
    }

    /** Auditor token: {@code scope: vetogate:audit}, {@code aud: vetogate}. */
    public static String auditor(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:audit"));
    }

    /** Agent token scoped to {@code tenant} (omits the {@code tenant} claim when {@code tenant} is {@code null}). */
    public static String agentForTenant(String agentId, String onBehalfOf, String tenant) {
        return agentForTenant(agentId, onBehalfOf, tenant, null);
    }

    /** Agent token scoped to {@code tenant} with an optional fixed {@code sid} session claim. */
    public static String agentForTenant(String agentId, String onBehalfOf, String tenant, String sessionId) {
        return token(SECRET, claims -> {
            claims.subject(agentId);
            if (onBehalfOf != null) {
                claims.claim("on_behalf_of", onBehalfOf);
            }
            if (tenant != null) {
                claims.claim("tenant", tenant);
            }
            if (sessionId != null) {
                claims.claim("sid", sessionId);
            }
        });
    }

    /** Approver token scoped to {@code tenant}: {@code scope: vetogate:approve}. */
    public static String approverForTenant(String sub, String tenant) {
        return token(SECRET, claims -> {
            claims.subject(sub).claim("scope", "vetogate:approve");
            if (tenant != null) {
                claims.claim("tenant", tenant);
            }
        });
    }

    /** Admin token scoped to {@code tenant}: {@code scope: vetogate:admin}. */
    public static String adminForTenant(String sub, String tenant) {
        return token(SECRET, claims -> {
            claims.subject(sub).claim("scope", "vetogate:admin");
            if (tenant != null) {
                claims.claim("tenant", tenant);
            }
        });
    }

    /** Auditor token scoped to {@code tenant}: {@code scope: vetogate:audit}. */
    public static String auditorForTenant(String sub, String tenant) {
        return token(SECRET, claims -> {
            claims.subject(sub).claim("scope", "vetogate:audit");
            if (tenant != null) {
                claims.claim("tenant", tenant);
            }
        });
    }

    /** Auditor + admin token scoped to {@code tenant}: {@code scope: vetogate:audit vetogate:admin}. */
    public static String auditorAdminForTenant(String sub, String tenant) {
        return token(SECRET, claims -> {
            claims.subject(sub).claim("scope", "vetogate:audit vetogate:admin");
            if (tenant != null) {
                claims.claim("tenant", tenant);
            }
        });
    }

    public static String token(String secret, Consumer<JwtClaimsSet.Builder> customizer) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300));
        customizer.accept(claims);
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
    }
}
