package dev.vetogate.gateway.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end Slack human-in-the-loop approval flow tests against a local fake Slack API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class SlackApprovalFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String BOT_TOKEN = "xoxb-test-vetogate-token";

    private static final String SIGNING_SECRET = "test-slack-signing-secret-0123456789";

    private static final String CHANNEL = "C_APPROVALS_TEST";

    private static final List<RecordedRequest> POST_MESSAGE_REQUESTS = new CopyOnWriteArrayList<>();

    private static final List<RecordedRequest> RESPONSE_URL_REQUESTS = new CopyOnWriteArrayList<>();

    private static ConfigurableApplicationContext payments;

    private static HttpServer fakeSlack;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        if (fakeSlack == null) {
            startFakeSlack();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
        registry.add("vetogate.approval.sync-wait", () -> "200ms");
        registry.add("vetogate.slack.enabled", () -> "true");
        registry.add("vetogate.slack.bot-token", () -> BOT_TOKEN);
        registry.add("vetogate.slack.signing-secret", () -> SIGNING_SECRET);
        registry.add("vetogate.slack.channel", () -> CHANNEL);
        registry.add("vetogate.slack.api-base-url", SlackApprovalFlowTest::fakeSlackBaseUrl);
        registry.add("vetogate.slack.approvers[U_MEHMET]", () -> "mehmet");
        registry.add("vetogate.slack.approvers[U_ALICE]", () -> "alice");
    }

    @AfterAll
    static void stopServices() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
        if (fakeSlack != null) {
            fakeSlack.stop(0);
            fakeSlack = null;
        }
    }

    @BeforeEach
    void clearRecordedRequests() {
        POST_MESSAGE_REQUESTS.clear();
        RESPONSE_URL_REQUESTS.clear();
    }

    @Test
    void highRiskCallPostsPendingMessageToSlackWithoutArguments() {
        String approvalId = createPendingApproval("SECRET-SLACK-ACC-1", 5000);

        RecordedRequest post = awaitPostMessageFor(approvalId);
        assertThat(post.authorization()).isEqualTo("Bearer " + BOT_TOKEN);
        assertThat(post.body()).doesNotContain("SECRET-SLACK-ACC-1");

        JsonNode payload = JSON.readTree(post.body());
        assertThat(payload.get("channel").asString()).isEqualTo(CHANNEL);
        assertThat(payload.get("text").asString()).isEqualTo("Approval needed: payments.refund_payment");
        assertThat(post.body())
                .contains(SlackApprovalNotifier.ACTION_APPROVE)
                .contains(SlackApprovalNotifier.ACTION_REJECT)
                .contains("Open in Vetogate")
                .contains(approvalId);
    }

    @Test
    void signedApprovalFromMappedApproverApprovesAndReplacesOriginalMessage() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-APPROVE", 2500);
        awaitPostMessageFor(approvalId);

        String responsePath = "/response/approve-" + approvalId;
        HttpResponse<String> ack = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_MEHMET",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                fakeSlackBaseUrl() + responsePath);

        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.body()).isEmpty();

        JsonNode approval = fetchApproval(approvalId);
        assertThat(approval.get("status").asString()).isEqualTo("APPROVED");
        assertThat(approval.get("decidedBy").asString()).isEqualTo("mehmet");
        assertThat(approval.get("decisionReason").asString()).isEqualTo("Decided in Slack by U_MEHMET");

        RecordedRequest update = awaitResponseCallback(responsePath);
        assertThat(update.authorization()).isNull();
        JsonNode updateJson = JSON.readTree(update.body());
        assertThat(updateJson.get("replace_original").booleanValue()).isTrue();
        assertThat(update.body()).contains("Approved by mehmet");
        assertThat(update.body())
                .doesNotContain(SlackApprovalNotifier.ACTION_APPROVE)
                .doesNotContain(SlackApprovalNotifier.ACTION_REJECT);

        HttpResponse<String> auditEvents = get(
                "/api/audit/events?approvalId=" + approvalId + "&type=approval.approved",
                TestTokens.auditor("sec-auditor"));
        assertThat(auditEvents.statusCode()).isEqualTo(200);
        assertThat(auditEvents.body())
                .contains("\"actor\":\"mehmet\"")
                .contains("Decided in Slack by U_MEHMET");
    }

    @Test
    void signedRejectionFromMappedApproverRejectsAndReplacesOriginalMessage() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-REJECT", 3500);
        awaitPostMessageFor(approvalId);

        String responsePath = "/response/reject-" + approvalId;
        HttpResponse<String> ack = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_MEHMET",
                SlackApprovalNotifier.ACTION_REJECT,
                approvalId,
                fakeSlackBaseUrl() + responsePath);

        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.body()).isEmpty();

        JsonNode approval = fetchApproval(approvalId);
        assertThat(approval.get("status").asString()).isEqualTo("REJECTED");
        assertThat(approval.get("decidedBy").asString()).isEqualTo("mehmet");
        assertThat(approval.get("decisionReason").asString()).isEqualTo("Decided in Slack by U_MEHMET");

        RecordedRequest update = awaitResponseCallback(responsePath);
        JsonNode updateJson = JSON.readTree(update.body());
        assertThat(updateJson.get("replace_original").booleanValue()).isTrue();
        assertThat(update.body()).contains("Rejected by mehmet");
        assertThat(update.body())
                .doesNotContain(SlackApprovalNotifier.ACTION_APPROVE)
                .doesNotContain(SlackApprovalNotifier.ACTION_REJECT);
    }

    @Test
    void invalidSignatureReturns401AndLeavesApprovalPending() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-BADSIG", 2000);
        awaitPostMessageFor(approvalId);

        String responsePath = "/response/badsig-" + approvalId;
        HttpResponse<String> rejected = postSlackInteraction(
                "wrong-signing-secret-000000000000000",
                Instant.now().getEpochSecond(),
                "U_MEHMET",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                fakeSlackBaseUrl() + responsePath);

        assertThat(rejected.statusCode()).isEqualTo(401);
        assertThat(rejected.body()).isEmpty();
        assertThat(fetchApproval(approvalId).get("status").asString()).isEqualTo("PENDING");
        assertThat(RESPONSE_URL_REQUESTS).noneMatch(r -> responsePath.equals(r.path()));
    }

    @Test
    void unknownSlackUserReceivesEphemeralErrorAndLeavesApprovalPending() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-UNKNOWN", 2000);
        awaitPostMessageFor(approvalId);

        String responsePath = "/response/unknown-" + approvalId;
        HttpResponse<String> ack = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_NOT_MAPPED",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                fakeSlackBaseUrl() + responsePath);

        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.body()).isEmpty();
        assertThat(fetchApproval(approvalId).get("status").asString()).isEqualTo("PENDING");

        RecordedRequest reply = awaitResponseCallback(responsePath);
        JsonNode replyJson = JSON.readTree(reply.body());
        assertThat(replyJson.get("response_type").asString()).isEqualTo("ephemeral");
        assertThat(replyJson.get("replace_original").booleanValue()).isFalse();
        assertThat(replyJson.get("text").asString()).isEqualTo("You are not an approver in Vetogate.");
    }

    @Test
    void requesterOnBehalfOfUserIsBlockedBySeparationOfDuties() throws Exception {
        // Agent token uses on_behalf_of="alice", and U_ALICE is mapped to "alice".
        String approvalId = createPendingApproval("ACC-SLACK-SOD", 2000);
        awaitPostMessageFor(approvalId);

        String responsePath = "/response/sod-" + approvalId;
        HttpResponse<String> ack = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_ALICE",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                fakeSlackBaseUrl() + responsePath);

        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.body()).isEmpty();
        assertThat(fetchApproval(approvalId).get("status").asString()).isEqualTo("PENDING");

        RecordedRequest reply = awaitResponseCallback(responsePath);
        JsonNode replyJson = JSON.readTree(reply.body());
        assertThat(replyJson.get("response_type").asString()).isEqualTo("ephemeral");
        assertThat(replyJson.get("replace_original").booleanValue()).isFalse();
        assertThat(replyJson.get("text").asString()).contains("Separation of duties");
    }

    @Test
    void secondClickAfterDecisionReceivesEphemeralConflictAndLeavesStateUnchanged() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-DOUBLE", 2000);
        awaitPostMessageFor(approvalId);

        String firstPath = "/response/first-" + approvalId;
        HttpResponse<String> firstAck = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_MEHMET",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                fakeSlackBaseUrl() + firstPath);
        assertThat(firstAck.statusCode()).isEqualTo(200);
        awaitResponseCallback(firstPath);

        String secondPath = "/response/second-" + approvalId;
        HttpResponse<String> secondAck = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_MEHMET",
                SlackApprovalNotifier.ACTION_REJECT,
                approvalId,
                fakeSlackBaseUrl() + secondPath);
        assertThat(secondAck.statusCode()).isEqualTo(200);
        assertThat(secondAck.body()).isEmpty();

        JsonNode approval = fetchApproval(approvalId);
        assertThat(approval.get("status").asString()).isEqualTo("APPROVED");
        assertThat(approval.get("decidedBy").asString()).isEqualTo("mehmet");

        RecordedRequest conflictReply = awaitResponseCallback(secondPath);
        JsonNode conflictJson = JSON.readTree(conflictReply.body());
        assertThat(conflictJson.get("response_type").asString()).isEqualTo("ephemeral");
        assertThat(conflictJson.get("replace_original").booleanValue()).isFalse();
        assertThat(conflictJson.get("text").asString()).contains("APPROVED");
    }

    @Test
    void untrustedResponseUrlProducesNoOutgoingRequest() throws Exception {
        String approvalId = createPendingApproval("ACC-SLACK-SSRF", 2000);
        awaitPostMessageFor(approvalId);

        HttpResponse<String> evilDomainAck = postSlackInteraction(
                SIGNING_SECRET,
                Instant.now().getEpochSecond(),
                "U_NOT_MAPPED",
                SlackApprovalNotifier.ACTION_APPROVE,
                approvalId,
                "https://evil.example/steal");
        assertThat(evilDomainAck.statusCode()).isEqualTo(200);
        assertThat(evilDomainAck.body()).isEmpty();

        AtomicInteger rogueHits = new AtomicInteger();
        HttpServer rogueServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        rogueServer.createContext("/", exchange -> {
            rogueHits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        rogueServer.start();
        try {
            String rogueUrl = "http://127.0.0.1:" + rogueServer.getAddress().getPort() + "/steal";
            HttpResponse<String> rogueAck = postSlackInteraction(
                    SIGNING_SECRET,
                    Instant.now().getEpochSecond(),
                    "U_NOT_MAPPED",
                    SlackApprovalNotifier.ACTION_APPROVE,
                    approvalId,
                    rogueUrl);
            assertThat(rogueAck.statusCode()).isEqualTo(200);
            assertThat(rogueAck.body()).isEmpty();

            Thread.sleep(200);
            assertThat(rogueHits.get()).isZero();
            assertThat(RESPONSE_URL_REQUESTS).isEmpty();
        }
        finally {
            rogueServer.stop(0);
        }
    }

    private String createPendingApproval(String accountId, int amount) {
        McpSchema.CallToolResult result = agent("test-agent", "alice").tool("payments.refund_payment")
                .arguments(Map.of("accountId", accountId, "amount", amount))
                .call();
        assertThat(result.isError()).isTrue();
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
        assertThat(structured).isNotNull();
        assertThat(structured.get("status")).isEqualTo("PENDING");
        return structured.get("approval_id").toString();
    }

    private JsonNode fetchApproval(String approvalId) throws IOException, InterruptedException {
        HttpResponse<String> response = get("/api/approvals/" + approvalId, TestTokens.approver("mehmet"));
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> postSlackInteraction(
            String secret,
            long epochSeconds,
            String slackUserId,
            String actionId,
            String approvalId,
            String responseUrl) throws IOException, InterruptedException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "block_actions");
        payload.put("user", Map.of("id", slackUserId, "username", slackUserId.toLowerCase(Locale.ROOT)));
        payload.put("response_url", responseUrl);
        payload.put("actions", List.of(Map.of("action_id", actionId, "value", approvalId)));

        String encodedForm = "payload=" + URLEncoder.encode(JSON.writeValueAsString(payload), StandardCharsets.UTF_8);
        byte[] rawBody = encodedForm.getBytes(StandardCharsets.UTF_8);
        String timestamp = Long.toString(epochSeconds);
        String signature = SlackSignatureVerifier.sign(secret, timestamp, rawBody);

        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + gatewayPort + "/api/slack/interactions"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header(SlackSignatureVerifier.TIMESTAMP_HEADER, timestamp)
                .header(SlackSignatureVerifier.SIGNATURE_HEADER, signature)
                .POST(HttpRequest.BodyPublishers.ofByteArray(rawBody))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private McpSyncClient agent(String agentId, String onBehalfOf) {
        String token = TestTokens.agent(agentId, onBehalfOf);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "*/*")
                .GET()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private static RecordedRequest awaitPostMessageFor(String approvalId) {
        RecordedRequest[] found = new RecordedRequest[1];
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> {
                    for (RecordedRequest req : POST_MESSAGE_REQUESTS) {
                        if (req.body().contains(approvalId)) {
                            found[0] = req;
                            return true;
                        }
                    }
                    return false;
                });
        return found[0];
    }

    private static RecordedRequest awaitResponseCallback(String path) {
        RecordedRequest[] found = new RecordedRequest[1];
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> {
                    for (RecordedRequest req : RESPONSE_URL_REQUESTS) {
                        if (path.equals(req.path())) {
                            found[0] = req;
                            return true;
                        }
                    }
                    return false;
                });
        return found[0];
    }

    private static void startFakeSlack() throws IOException {
        fakeSlack = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fakeSlack.createContext("/chat.postMessage", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            POST_MESSAGE_REQUESTS.add(new RecordedRequest(exchange.getRequestURI().getPath(), auth, body));
            respondOk(exchange);
        });
        fakeSlack.createContext("/response", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            RESPONSE_URL_REQUESTS.add(new RecordedRequest(exchange.getRequestURI().getPath(), auth, body));
            respondOk(exchange);
        });
        fakeSlack.start();
    }

    private static void respondOk(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, ok.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(ok);
        }
        exchange.close();
    }

    private static String fakeSlackBaseUrl() {
        return "http://127.0.0.1:" + fakeSlack.getAddress().getPort();
    }

    private record RecordedRequest(String path, String authorization, String body) {
    }
}
