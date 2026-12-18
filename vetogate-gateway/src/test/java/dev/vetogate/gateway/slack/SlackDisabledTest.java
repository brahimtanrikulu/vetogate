package dev.vetogate.gateway.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Verifies that when {@code vetogate.slack.enabled} is not enabled (the default), Slack beans
 * are absent and {@code POST /api/slack/interactions} is not reachable.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class SlackDisabledTest {

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Test
    void slackBeansAreNotRegisteredByDefault() {
        assertThat(context.getBeanProvider(SlackInteractionController.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(SlackApprovalNotifier.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(SlackClient.class).getIfAvailable()).isNull();
        assertThat(context.getBeanProvider(SlackSignatureVerifier.class).getIfAvailable()).isNull();
    }

    @Test
    void slackInteractionsEndpointIsNotReachableWhenDisabled() throws Exception {
        HttpRequest anonymous = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/slack/interactions"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("payload=%7B%7D"))
                .build();

        HttpRequest withApproverJwt = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/slack/interactions"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Authorization", "Bearer " + TestTokens.approver("mehmet"))
                .POST(HttpRequest.BodyPublishers.ofString("payload=%7B%7D"))
                .build();

        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> anonymousRes = http.send(anonymous, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertThat(anonymousRes.statusCode()).isNotEqualTo(200);
            assertThat(anonymousRes.statusCode()).isIn(401, 403, 404);

            HttpResponse<String> jwtRes = http.send(withApproverJwt, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertThat(jwtRes.statusCode()).isNotEqualTo(200);
            assertThat(jwtRes.statusCode()).isIn(401, 403, 404);
        }
    }
}
