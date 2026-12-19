package dev.vetogate.gateway.approval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Phase 3a end-to-end human-in-the-loop (HITL) approval flow tests: PENDING, synchronous wait,
 * {@code gateway.check_approval}, idempotency, separation of duties, authorization, rejection,
 * expiration, agent isolation, and argument immutability.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class ApprovalFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Pattern REFUND_ID = Pattern.compile("refund ([0-9a-f-]{36})");

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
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
    void highRiskCallReturnsPendingAndIsQueryableViaApiAndCheckApproval() throws Exception {
        McpSchema.CallToolResult result = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-PENDING", "amount", 5000))
                .call();

        assertThat(result.isError()).isTrue();
        String approvalId = extractApprovalId(result);
        assertThat(text(result)).contains(approvalId).contains("PENDING").contains("gateway.check_approval");
        assertThat(structured(result).get("status")).isEqualTo("PENDING");
        assertThat(structured(result).get("approval_url")).asString().endsWith("/" + approvalId);

        HttpResponse<String> getResponse = get(gatewayPort, "/api/approvals/" + approvalId, TestTokens.approver("mehmet"));
        assertThat(getResponse.statusCode()).isEqualTo(200);
        JsonNode approvalJson = JSON.readTree(getResponse.body());
        assertThat(approvalJson.get("status").asString()).isEqualTo("PENDING");
        assertThat(approvalJson.get("tool").asString()).isEqualTo("payments.refund_payment");
        assertThat(approvalJson.get("arguments").get("accountId").asString()).isEqualTo("ACC-PENDING");
        assertThat(approvalJson.get("arguments").get("amount").asInt()).isEqualTo(5000);

        HttpResponse<String> listResponse = get(gatewayPort, "/api/approvals?status=PENDING", TestTokens.approver("mehmet"));
        assertThat(listResponse.statusCode()).isEqualTo(200);
        assertThat(listResponse.body()).contains(approvalId);

        McpSchema.CallToolResult checkPending = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(checkPending.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(checkPending)).contains("Approval pending").contains(approvalId);
        assertThat(structured(checkPending).get("status")).isEqualTo("PENDING");

        assertThat(balance(gatewayPort, "ACC-PENDING")).contains("Account not found: ACC-PENDING");
    }

    @Test
    void checkApprovalExecutesApprovedCallExactlyOnce() throws Exception {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-CHECK", "amount", 1500))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> approveResponse = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"), "{\"reason\":\"Looks good\"}");
        assertThat(approveResponse.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(approveResponse.body()).get("status").asString()).isEqualTo("APPROVED");

        McpSchema.CallToolResult executed = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(executed)).contains("Refund processed: ACC-CHECK 1500.0");

        assertThat(balance(gatewayPort, "ACC-CHECK")).contains("ACC-CHECK balance: 1500.0");
    }

    @Test
    void concurrentAndRepeatedCheckApprovalExecutesUpstreamOnlyOnce() throws Exception {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-IDEMP", "amount", 3000))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> approveResponse = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"), "{}");
        assertThat(approveResponse.statusCode()).isEqualTo(200);

        int threads = 5;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<McpSchema.CallToolResult> results = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<McpSchema.CallToolResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    McpSyncClient client = agent(gatewayPort, "test-agent");
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return client.tool("gateway.check_approval")
                            .arguments(Map.of("approval_id", approvalId))
                            .call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<McpSchema.CallToolResult> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
        }

        // Poll once more after concurrent calls: must return the same stored result.
        McpSchema.CallToolResult followUp = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(followUp.isError()).isNotEqualTo(Boolean.TRUE);
        results.add(followUp);

        List<McpSchema.CallToolResult> successes = results.stream()
                .filter(r -> !Boolean.TRUE.equals(r.isError()))
                .toList();
        assertThat(successes).hasSizeGreaterThanOrEqualTo(2);

        Set<String> refundIds = successes.stream()
                .map(ApprovalFlowTest::extractRefundId)
                .collect(Collectors.toSet());
        assertThat(refundIds).hasSize(1);

        // Concurrent calls arriving mid-execution may only return the "currently executing" error.
        results.stream()
                .filter(r -> Boolean.TRUE.equals(r.isError()))
                .forEach(r -> assertThat(text(r)).contains("currently executing"));

        // Balance must increase by 3000.0 exactly once, not 3000 * 5.
        assertThat(balance(gatewayPort, "ACC-IDEMP")).contains("ACC-IDEMP balance: 3000.0");
    }

    @Test
    void separationOfDutiesBlocksRequesterAndOnBehalfOfUser() throws Exception {
        // TestTokens.agent("test-agent") -> sub="test-agent", on_behalf_of="ayse".
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-SOD", "amount", 2000))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> ayseApprove = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("ayse"), "{}");
        assertThat(ayseApprove.statusCode()).isEqualTo(403);
        assertThat(JSON.readTree(ayseApprove.body()).get("detail").asString()).contains("Separation of duties");

        HttpResponse<String> ayseReject = post(gatewayPort, "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("ayse"), "{\"reason\":\"rejecting my own request\"}");
        assertThat(ayseReject.statusCode()).isEqualTo(403);

        HttpResponse<String> agentApprove = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("test-agent"), "{}");
        assertThat(agentApprove.statusCode()).isEqualTo(403);

        HttpResponse<String> agentReject = post(gatewayPort, "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("test-agent"), "{\"reason\":\"agent rejection\"}");
        assertThat(agentReject.statusCode()).isEqualTo(403);

        HttpResponse<String> mehmetApprove = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"), "{\"reason\":\"Independent approval\"}");
        assertThat(mehmetApprove.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(mehmetApprove.body()).get("status").asString()).isEqualTo("APPROVED");
    }

    @Test
    void agentWithoutApproveScopeReceives403OnApprovalApi() throws Exception {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-NOSCOPE", "amount", 2000))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> approveAttempt = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.agent("other-agent"), "{}");
        assertThat(approveAttempt.statusCode()).isEqualTo(403);
        assertThat(JSON.readTree(approveAttempt.body()).get("detail").asString()).isNotBlank();

        HttpResponse<String> listAttempt = get(gatewayPort, "/api/approvals", TestTokens.agent("other-agent"));
        assertThat(listAttempt.statusCode()).isEqualTo(403);
    }

    @Test
    void rejectRequiresReasonAndBlocksExecution() throws Exception {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-REJECT", "amount", 4000))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> withoutReason = post(gatewayPort, "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("mehmet"), "{}");
        assertThat(withoutReason.statusCode()).isEqualTo(400);
        assertThat(JSON.readTree(withoutReason.body()).get("detail").asString()).contains("reason");

        HttpResponse<String> blankReason = post(gatewayPort, "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("mehmet"), "{\"reason\":\"   \"}");
        assertThat(blankReason.statusCode()).isEqualTo(400);

        HttpResponse<String> rejected = post(gatewayPort, "/api/approvals/" + approvalId + "/reject",
                TestTokens.approver("mehmet"), "{\"reason\":\"Budget limit exceeded\"}");
        assertThat(rejected.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(rejected.body()).get("status").asString()).isEqualTo("REJECTED");

        // Attempting to approve an already rejected record -> 409 Conflict.
        HttpResponse<String> approveAfterReject = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"), "{}");
        assertThat(approveAfterReject.statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(approveAfterReject.body()).get("detail").asString()).contains("REJECTED");

        McpSchema.CallToolResult checked = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(checked.isError()).isTrue();
        assertThat(text(checked)).contains("Budget limit exceeded");

        assertThat(balance(gatewayPort, "ACC-REJECT")).contains("Account not found: ACC-REJECT");
    }

    @Test
    void otherAgentCannotSeeAnotherAgentsApproval() {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-OTHER", "amount", 2000))
                .call();
        String approvalId = extractApprovalId(pending);

        McpSchema.CallToolResult otherCheck = agent(gatewayPort, "other-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(otherCheck.isError()).isTrue();
        assertThat(text(otherCheck)).contains("Approval not found");

        McpSchema.CallToolResult badUuid = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", "not-a-uuid"))
                .call();
        assertThat(badUuid.isError()).isTrue();
        assertThat(text(badUuid)).contains("Approval not found");
    }

    @Test
    void executionUsesRecordedArgumentsOnly() throws Exception {
        McpSchema.CallToolResult pending = agent(gatewayPort, "test-agent").tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-ARGS", "amount", 1234))
                .call();
        String approvalId = extractApprovalId(pending);

        HttpResponse<String> approved = post(gatewayPort, "/api/approvals/" + approvalId + "/approve",
                TestTokens.approver("mehmet"), "{}");
        assertThat(approved.statusCode()).isEqualTo(200);

        // Even if the agent tries to pass a different account/amount to check_approval, they are ignored.
        McpSchema.CallToolResult executed = agent(gatewayPort, "test-agent").tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId, "accountId", "ACC-HACK", "amount", 999999))
                .call();
        assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(executed)).contains("Refund processed: ACC-ARGS 1234.0");

        assertThat(balance(gatewayPort, "ACC-ARGS")).contains("ACC-ARGS balance: 1234.0");
        assertThat(balance(gatewayPort, "ACC-HACK")).contains("Account not found: ACC-HACK");
    }

    @Nested
    // Below the MCP client's 20 s round timeout, with headroom for slow CI runners.
    @TestPropertySource(properties = "vetogate.approval.sync-wait=15s")
    class SyncWaitApproval {

        @LocalServerPort
        int syncPort;

        @Autowired
        org.springframework.jdbc.core.JdbcTemplate syncJdbc;

        @Test
        void approvalWithinSyncWaitReturnsActualResultOnFirstCall() throws Exception {
            // Warm up this context (new Spring context, upstream connections, catalog) so the timed
            // part below measures the approval, not the cold start.
            McpSyncClient warmAgent = agent(syncPort, "test-agent");
            assertThat(warmAgent.tool("payments.get_balance").arguments(Map.of("accountId", "ACC-WARM")).call()
                    .isError()).isNotEqualTo(Boolean.TRUE);

            // A dedicated thread: on a 2-CPU CI runner the common ForkJoinPool has a single thread, and
            // blocking it with this long call starved other work in the JVM.
            ExecutorService callExecutor = Executors.newSingleThreadExecutor();
            CompletableFuture<McpSchema.CallToolResult> callFuture = CompletableFuture.supplyAsync(() ->
                    warmAgent.tool("payments.refund_payment")
                            .arguments(Map.of("accountId", "ACC-SYNC", "amount", 2500))
                            .call(), callExecutor);
            callExecutor.shutdown();

            // Approve via REST as soon as the PENDING record appears in the database.
            String[] foundId = new String[1];
            String[] lastList = new String[1];
            try {
            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(100))
                    .until(() -> {
                        HttpResponse<String> list = get(syncPort, "/api/approvals?status=PENDING",
                                TestTokens.approver("mehmet"));
                        String body = list.body() == null ? "" : list.body();
                        lastList[0] = "HTTP " + list.statusCode() + " " + body.substring(0, Math.min(body.length(), 1500));
                        if (list.statusCode() != 200) {
                            return false;
                        }
                        for (JsonNode node : JSON.readTree(list.body())) {
                            JsonNode args = node.get("arguments");
                            if (args != null && "ACC-SYNC".equals(args.path("accountId").asString(""))) {
                                foundId[0] = node.get("id").asString();
                                return true;
                            }
                        }
                        return false;
                    });
            }
            catch (org.awaitility.core.ConditionTimeoutException e) {
                String callState = callFuture.isDone()
                        ? "done: " + callFuture.handle((r, t) -> t != null ? t.toString() : text(r)).join()
                        : "still running";
                List<Map<String, Object>> rows = syncJdbc.queryForList(
                        "select id, status, tenant_id, created_at from approvals where arguments->>'accountId' = 'ACC-SYNC'");
                throw new AssertionError("Pending approval for ACC-SYNC not listed; syncPort=" + syncPort
                        + " gatewayPort=" + gatewayPort + " call=" + callState + " rows=" + rows
                        + " last list response: " + lastList[0], e);
            }

            HttpResponse<String> approveResponse = post(syncPort, "/api/approvals/" + foundId[0] + "/approve",
                    TestTokens.approver("mehmet"), "{\"reason\":\"Fast approval\"}");
            assertThat(approveResponse.statusCode()).isEqualTo(200);

            McpSchema.CallToolResult firstCallResult = callFuture.get(30, TimeUnit.SECONDS);
            assertThat(firstCallResult.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(text(firstCallResult)).contains("Refund processed: ACC-SYNC 2500.0");
            assertThat(balance(syncPort, "ACC-SYNC")).contains("ACC-SYNC balance: 2500.0");
        }
    }

    @Nested
    @TestPropertySource(properties = {
            "vetogate.approval.ttl=1s",
            "vetogate.approval.sync-wait=200ms"
    })
    class ShortTtlExpiry {

        @LocalServerPort
        int expiryPort;

        @Autowired
        ApprovalService expiryApprovalService;

        @Test
        void expiredApprovalCannotBeApprovedOrExecuted() throws Exception {
            McpSchema.CallToolResult pending = agent(expiryPort, "test-agent").tool("payments.refund_payment")
                    .arguments(Map.of("accountId", "ACC-EXPIRY", "amount", 6000))
                    .call();
            assertThat(pending.isError()).isTrue();
            String approvalId = extractApprovalId(pending);

            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(150))
                    .untilAsserted(() -> {
                        expiryApprovalService.expireDue();
                        HttpResponse<String> response = get(expiryPort, "/api/approvals/" + approvalId,
                                TestTokens.approver("mehmet"));
                        assertThat(response.statusCode()).isEqualTo(200);
                        assertThat(JSON.readTree(response.body()).get("status").asString()).isEqualTo("EXPIRED");
                    });

            HttpResponse<String> approveExpired = post(expiryPort, "/api/approvals/" + approvalId + "/approve",
                    TestTokens.approver("mehmet"), "{}");
            assertThat(approveExpired.statusCode()).isEqualTo(409);
            assertThat(JSON.readTree(approveExpired.body()).get("detail").asString()).contains("EXPIRED");

            McpSchema.CallToolResult checkExpired = agent(expiryPort, "test-agent").tool("gateway.check_approval")
                    .arguments(Map.of("approval_id", approvalId))
                    .call();
            assertThat(checkExpired.isError()).isTrue();
            assertThat(text(checkExpired)).contains("Approval expired");

            assertThat(balance(expiryPort, "ACC-EXPIRY")).contains("Account not found: ACC-EXPIRY");
        }
    }

    private static McpSyncClient agent(int port, String agentId) {
        String token = TestTokens.agent(agentId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private static String balance(int port, String accountId) {
        McpSchema.CallToolResult result = agent(port, "test-agent").tool("payments.get_balance")
                .arguments(Map.of("accountId", accountId))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        return text(result);
    }

    private static HttpResponse<String> get(int port, String path, String token)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static HttpResponse<String> post(int port, String path, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(McpSchema.CallToolResult result) {
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        return (Map<String, Object>) result.structuredContent();
    }

    private static String extractApprovalId(McpSchema.CallToolResult result) {
        Object id = structured(result).get("approval_id");
        assertThat(id).asString().matches("[0-9a-f-]{36}");
        return id.toString();
    }

    private static String extractRefundId(McpSchema.CallToolResult result) {
        String content = text(result);
        Matcher matcher = REFUND_ID.matcher(content);
        assertThat(matcher.find()).as("Expected refund ID in: %s", content).isTrue();
        return matcher.group(1);
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
