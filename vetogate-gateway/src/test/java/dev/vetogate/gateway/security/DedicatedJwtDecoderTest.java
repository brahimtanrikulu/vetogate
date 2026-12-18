package dev.vetogate.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import javax.crypto.spec.SecretKeySpec;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Verifies that when the application context provides both a host {@link JwtDecoder} and a
 * dedicated {@code vetogateJwtDecoder} bean, Vetogate's gateway chain uses
 * {@code vetogateJwtDecoder} while leaving the host's {@link JwtDecoder} untouched.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({
        PostgresTestConfig.class,
        RedisTestConfig.class,
        DedicatedJwtDecoderTest.HostAndVetogateDecodersConfig.class
})
class DedicatedJwtDecoderTest {

    static final String DEDICATED_SECRET = "dedicated-vetogate-decoder-secret-0123456789";

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    JwtDecoder hostJwtDecoder;

    @DynamicPropertySource
    static void registerUpstreams(DynamicPropertyRegistry registry) {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
    }

    @AfterAll
    static void stopUpstreams() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
    }

    @Test
    void mcpUsesVetogateJwtDecoderWhileHostJwtDecoderRemainsUntouched() {
        String vetogateToken = TestTokens.token(DEDICATED_SECRET, claims -> claims
                .subject("test-agent")
                .claim("on_behalf_of", "ayse"));

        // Host's primary JwtDecoder still rejects every token.
        assertThatThrownBy(() -> hostJwtDecoder.decode(vetogateToken))
                .isInstanceOf(BadJwtException.class)
                .hasMessageContaining("host decoder");

        // Vetogate's /mcp endpoint authenticates using vetogateJwtDecoder.
        McpSyncClient client = McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + vetogateToken)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder("test-agent", "0.0.1").build())
                .build();

        List<String> tools = client.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(tools).contains("payments.get_balance", "gateway.check_approval");

        McpSchema.CallToolResult result = client.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void mcpRejectsRequestsWithWrongSecretOrNoToken() throws Exception {
        HttpResponse<String> noToken = postMcp(null);
        assertThat(noToken.statusCode()).isEqualTo(401);

        // Token signed with application-test.yml's dev-hmac-secret is rejected because the explicit
        // vetogateJwtDecoder bean takes precedence.
        HttpResponse<String> wrongSecret = postMcp(TestTokens.agent("test-agent"));
        assertThat(wrongSecret.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> postMcp(String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", "server/discover")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{}}"));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class HostAndVetogateDecodersConfig {

        @Bean
        @Primary
        JwtDecoder hostJwtDecoder() {
            return token -> {
                throw new BadJwtException("Rejected by host decoder");
            };
        }

        @Bean(SecurityConfig.VETOGATE_JWT_DECODER_BEAN_NAME)
        JwtDecoder vetogateJwtDecoder(OAuth2TokenValidator<Jwt> agentClaimValidator) {
            byte[] secret = DEDICATED_SECRET.getBytes(StandardCharsets.UTF_8);
            NimbusJwtDecoder decoder = NimbusJwtDecoder
                    .withSecretKey(new SecretKeySpec(secret, "HmacSHA256"))
                    .macAlgorithm(MacAlgorithm.HS256)
                    .build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefault(), agentClaimValidator));
            return decoder;
        }
    }
}
