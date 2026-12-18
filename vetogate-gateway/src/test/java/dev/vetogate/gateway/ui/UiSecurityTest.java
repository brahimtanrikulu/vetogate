package dev.vetogate.gateway.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Approval UI serving and security boundary tests ({@code dev-login=false}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class UiSecurityTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired(required = false)
    DevTokenController devTokenController;

    @Test
    void approvalsRootServesIndexHtmlWithSecurityHeaders() throws Exception {
        HttpResponse<String> response = get("/approvals/");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("text/html"));
        assertThat(response.body()).contains("<app-root");
        assertThat(response.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp)
                        .contains("script-src 'self'")
                        .contains("style-src 'self' 'unsafe-inline'")
                        .contains("connect-src 'self';")
                        .contains("frame-ancestors 'none'"));
        assertThat(response.headers().firstValue("X-Frame-Options")).hasValue("DENY");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(response.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
    }

    @Test
    void approvalsWithoutTrailingSlashRedirectsToSlash() throws Exception {
        HttpResponse<String> response = get("/approvals");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location"))
                .hasValueSatisfying(location -> assertThat(location).endsWith("/approvals/"));
    }

    @Test
    void approvalsSpaRoutesForwardToIndexHtml() throws Exception {
        HttpResponse<String> detail = get("/approvals/" + UUID.randomUUID());
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("text/html"));
        assertThat(detail.body()).contains("<app-root");
        assertThat(detail.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp).contains("script-src 'self'"));

        HttpResponse<String> login = get("/approvals/login");
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(login.body()).contains("<app-root");

        HttpResponse<String> callback = get("/approvals/callback");
        assertThat(callback.statusCode()).isEqualTo(200);
        assertThat(callback.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("text/html"));
        assertThat(callback.body()).contains("<app-root");
        assertThat(callback.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp).contains("connect-src 'self';"));

        HttpResponse<String> audit = get("/approvals/audit");
        assertThat(audit.statusCode()).isEqualTo(200);
        assertThat(audit.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("text/html"));
        assertThat(audit.body()).contains("<app-root");
        assertThat(audit.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(csp -> assertThat(csp).contains("script-src 'self'"));
    }

    @Test
    void pathTraversalDoesNotExposeApprovalsApi() throws Exception {
        HttpResponse<String> traversal = get("/approvals/../api/approvals");
        assertThat(traversal.statusCode()).isIn(400, 401, 403);

        HttpResponse<String> directApi = get("/api/approvals");
        assertThat(directApi.statusCode()).isEqualTo(401);
    }

    @Test
    void postToApprovalsUiIsRejected() throws Exception {
        HttpResponse<String> response = post("/approvals/", "{}");

        assertThat(response.statusCode()).isIn(401, 403);
    }

    @Test
    void mcpEndpointStillRequiresAuthentication() throws Exception {
        HttpResponse<String> response = post("/mcp",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{}}");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void uiConfigIsPublicAndReportsDevLoginDisabled() throws Exception {
        HttpResponse<String> response = get("/api/ui/config");

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("devLogin").isBoolean()).isTrue();
        assertThat(body.get("devLogin").booleanValue()).isFalse();
        assertThat(body.has("oidc")).isTrue();
        assertThat(body.get("oidc").isNull()).isTrue();
        assertThat(response.headers().firstValue("Content-Security-Policy")).isEmpty();
    }

    @Test
    void devTokenEndpointIsClosedWhenDevLoginDisabled() throws Exception {
        assertThat(devTokenController).isNull();

        HttpResponse<String> response = post("/api/dev/token", "{\"subject\":\"mehmet\"}");
        assertThat(response.statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        try (HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
