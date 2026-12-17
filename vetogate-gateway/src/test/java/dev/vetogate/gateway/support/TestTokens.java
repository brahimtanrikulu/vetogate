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

/** Test profiliyle ({@code application-test.yml}) aynı anahtarla HS256 token üretir. */
public final class TestTokens {

    public static final String SECRET = "test-only-hmac-secret-0123456789-abcdef";

    private TestTokens() {
    }

    /** Geçerli token: ajan {@code agentId}, kullanıcı {@code ayse}, 5 dakika geçerli. */
    public static String agent(String agentId) {
        return agent(agentId, "ayse");
    }

    /** Geçerli ajan token'ı; {@code onBehalfOf} {@code null} ise claim eklenmez. */
    public static String agent(String agentId, String onBehalfOf) {
        return token(SECRET, claims -> {
            claims.subject(agentId);
            if (onBehalfOf != null) {
                claims.claim("on_behalf_of", onBehalfOf);
            }
        });
    }

    /** Onaycı token'ı: {@code scope: vetogate:approve}, {@code aud: vetogate}. */
    public static String approver(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:approve"));
    }

    /** Yönetici token'ı: {@code scope: vetogate:admin}, {@code aud: vetogate}. */
    public static String admin(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:admin"));
    }

    /** Auditor token: {@code scope: vetogate:audit}, {@code aud: vetogate}. */
    public static String auditor(String sub) {
        return token(SECRET, claims -> claims.subject(sub).claim("scope", "vetogate:audit"));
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
