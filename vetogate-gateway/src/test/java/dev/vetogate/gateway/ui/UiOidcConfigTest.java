package dev.vetogate.gateway.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * Integration tests verifying approval UI OIDC configuration ({@code /api/ui/config}),
 * CSP {@code connect-src} extension, and {@code /approvals/callback} SPA forwarding.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "vetogate.ui.oidc.issuer=https://idp.example.test/realms/x",
        "vetogate.ui.oidc.client-id=vetogate-ui"
})
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class UiOidcConfigTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Test
    void uiConfigReturnsConfiguredOidcClientAndDefaultScope() throws Exception {
        HttpResponse<String> response = get("/api/ui/config");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("devLogin").isBoolean()).isTrue();
        assertThat(body.get("devLogin").booleanValue()).isFalse();

        JsonNode oidc = body.get("oidc");
        assertThat(oidc).isNotNull();
        assertThat(oidc.isObject()).isTrue();
        assertThat(oidc.get("issuer").asString()).isEqualTo("https://idp.example.test/realms/x");
        assertThat(oidc.get("clientId").asString()).isEqualTo("vetogate-ui");
        assertThat(oidc.get("scope").asString()).isEqualTo("openid vetogate:approve vetogate:audit");
    }

    @Test
    void approvalsCspExtendsConnectSrcWithIssuerOriginOnly() throws Exception {
        HttpResponse<String> response = get("/approvals/");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp)
                        .contains("connect-src 'self' https://idp.example.test;")
                        .doesNotContain("/realms/x")
                        .contains("script-src 'self'")
                        .contains("style-src 'self' 'unsafe-inline'")
                        .contains("frame-ancestors 'none'"));
    }

    @Test
    void approvalsCallbackRouteServesSpaWithOidcCsp() throws Exception {
        HttpResponse<String> response = get("/approvals/callback");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("text/html"));
        assertThat(response.body()).contains("<app-root");
        assertThat(response.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp)
                        .contains("connect-src 'self' https://idp.example.test;"));
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        try (HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
