package dev.vetogate.gateway.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * Yerel geliştirici girişi testleri ({@code vetogate.security.dev-login=true}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = "vetogate.security.dev-login=true")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class DevLoginTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    void uiConfigReportsDevLoginEnabled() throws Exception {
        HttpResponse<String> response = get("/api/ui/config", null);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("devLogin").isBoolean()).isTrue();
        assertThat(body.get("devLogin").booleanValue()).isTrue();
    }

    @Test
    void issuesValidOneHourApproverTokenAcceptedByApprovalsApi() throws Exception {
        Instant before = Instant.now();
        HttpResponse<String> tokenResponse = post("/api/dev/token", "{\"subject\":\"mehmet\"}");
        Instant after = Instant.now();

        assertThat(tokenResponse.statusCode()).isEqualTo(200);
        JsonNode body = JSON.readTree(tokenResponse.body());
        String token = body.get("token").asString();
        Instant expiresAt = Instant.parse(body.get("expiresAt").asString());
        assertThat(token).isNotBlank();

        Jwt jwt = jwtDecoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo("mehmet");
        assertThat(jwt.getAudience()).contains("vetogate");
        assertThat(jwt.getClaimAsString("scope")).isEqualTo("vetogate:approve");
        assertThat(jwt.getExpiresAt()).isEqualTo(expiresAt);
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofHours(1));
        assertThat(expiresAt).isBetween(before.plus(Duration.ofMinutes(59)), after.plus(Duration.ofMinutes(61)));

        HttpResponse<String> approvals = get("/api/approvals", token);
        assertThat(approvals.statusCode()).isEqualTo(200);

        HttpResponse<String> circuits = get("/api/circuits", token);
        assertThat(circuits.statusCode()).isEqualTo(403);

        HttpResponse<String> audit = get("/api/audit/verify", token);
        assertThat(audit.statusCode()).isEqualTo(403);
    }

    @Test
    void issuesAdminTokenWhenAdminFlagIsTrue() throws Exception {
        HttpResponse<String> tokenResponse = post("/api/dev/token", "{\"subject\":\"mehmet\",\"admin\":true}");

        assertThat(tokenResponse.statusCode()).isEqualTo(200);
        String token = JSON.readTree(tokenResponse.body()).get("token").asString();
        Jwt jwt = jwtDecoder.decode(token);
        assertThat(jwt.getClaimAsString("scope")).isEqualTo("vetogate:approve vetogate:admin vetogate:audit");

        assertThat(get("/api/approvals", token).statusCode()).isEqualTo(200);
        assertThat(get("/api/circuits", token).statusCode()).isEqualTo(200);
        assertThat(get("/api/audit/verify", token).statusCode()).isEqualTo(200);
    }

    @Test
    void adminFalseDoesNotGrantAdminScope() throws Exception {
        HttpResponse<String> tokenResponse = post("/api/dev/token", "{\"subject\":\"mehmet\",\"admin\":false}");

        assertThat(tokenResponse.statusCode()).isEqualTo(200);
        String token = JSON.readTree(tokenResponse.body()).get("token").asString();
        Jwt jwt = jwtDecoder.decode(token);
        assertThat(jwt.getClaimAsString("scope")).isEqualTo("vetogate:approve");
        assertThat(get("/api/circuits", token).statusCode()).isEqualTo(403);
    }

    @ParameterizedTest
    @MethodSource("invalidSubjects")
    void rejectsInvalidSubjectWith400ProblemDetail(String invalidSubject) throws Exception {
        String payload = JSON.writeValueAsString(Map.of("subject", invalidSubject));
        HttpResponse<String> response = post("/api/dev/token", payload);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(value).contains("application/problem+json"));
        JsonNode problem = JSON.readTree(response.body());
        assertThat(problem.get("title").asString()).isNotBlank();
        assertThat(problem.get("detail").asString()).isNotBlank();
    }

    static Stream<String> invalidSubjects() {
        return Stream.of("a b", "", "   ", "a".repeat(65), "<script>");
    }

    @Test
    void rejectsMissingOrMalformedBodyWith400() throws Exception {
        HttpResponse<String> missingSubject = post("/api/dev/token", "{}");
        assertThat(missingSubject.statusCode()).isEqualTo(400);

        HttpResponse<String> malformed = post("/api/dev/token", "not-json");
        assertThat(malformed.statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "application/json")
                .GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
