package dev.vetogate.sample.orders.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Issues HS256 agent tokens signed with the test secret in {@code application-test.yml}. */
public final class TestTokens {

    public static final String SECRET = "test-only-hmac-secret-0123456789-abcdef";

    private TestTokens() {
    }

    /** Valid agent token for {@code agentId}, acting on behalf of {@code ayse}, valid for 5 minutes. */
    public static String agent(String agentId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(agentId)
                .claim("on_behalf_of", "ayse")
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        var key = new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
