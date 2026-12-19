package dev.vetogate.demoagent;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Demo agent: connects to the gateway, demonstrates rejection of an unauthenticated
 * request, lists the unified catalog, calls tools across two upstreams, demonstrates
 * prompt-injection containment and human approval workflows, trips and resets the loop
 * circuit breaker, and verifies the tamper-evident audit chain.
 * <p>
 * No real LLM is used; the MCP calls an agent would make are invoked sequentially.
 */
@SpringBootApplication
public class DemoAgentApplication {

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(3);

    private static final int MAX_LOOP_ATTEMPTS = 10;

    private static final String AUTO_APPROVER = "mehmet";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Gateway session header; one value per customer conversation, so approvers see what came before. */
    private static final String SESSION_HEADER = "X-Gateway-Session";

    /** Session of the conversation the assistant is currently in. */
    private static final AtomicReference<String> CONVERSATION = new AtomicReference<>(newConversationId());

    /** Writes UTF-8 regardless of the console code page (matching logs). */
    private static final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true,
            StandardCharsets.UTF_8);

    public static void main(String[] args) {
        try {
            int exitCode = SpringApplication.exit(SpringApplication.run(DemoAgentApplication.class, args));
            System.exit(exitCode);
        }
        catch (Exception e) {
            System.exit(1);
        }
    }

    @Bean
    ApplicationRunner demo(
            @Value("${vetogate.demo.gateway-url}") String gatewayUrl,
            @Value("${vetogate.demo.dev-hmac-secret:}") String secret,
            @Value("${vetogate.demo.token-uri:}") String tokenUri,
            @Value("${vetogate.demo.client-id:}") String clientId,
            @Value("${vetogate.demo.client-secret:}") String clientSecret,
            @Value("${vetogate.demo.agent-id}") String agentId,
            @Value("${vetogate.demo.on-behalf-of}") String onBehalfOf,
            @Value("${vetogate.demo.skip-injection:false}") boolean skipInjection,
            @Value("${vetogate.demo.skip-approval:false}") boolean skipApproval,
            @Value("${vetogate.demo.skip-loop:false}") boolean skipLoop,
            @Value("${vetogate.demo.skip-audit:false}") boolean skipAudit,
            @Value("${vetogate.demo.auto-decide:false}") boolean autoDecide,
            @Value("${vetogate.demo.approval-wait:5m}") Duration approvalWait,
            @Value("${vetogate.demo.call-timeout:90s}") Duration callTimeout) {
        boolean clientCredentialsMode = tokenUri != null && !tokenUri.isBlank();
        if (clientCredentialsMode && autoDecide) {
            throw new IllegalStateException(
                    "vetogate.demo.auto-decide=true cannot be used together with vetogate.demo.token-uri "
                            + "(auto-decide requires local dev-login HS256 approver tokens)");
        }
        if (clientCredentialsMode
                && (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank())) {
            throw new IllegalStateException(
                    "vetogate.demo.client-id and vetogate.demo.client-secret are required when "
                            + "vetogate.demo.token-uri is set");
        }
        return args -> {
            out.println("1) Request without token");
            int unauthStatus = unauthenticatedStatus(gatewayUrl);
            out.println("   HTTP " + unauthStatus + " (expected: 401)");
            if (autoDecide && unauthStatus != 401) {
                throw new IllegalStateException("Step 1 failed: expected HTTP 401 without token, got " + unauthStatus);
            }

            Supplier<String> tokenSupplier;
            if (clientCredentialsMode) {
                tokenSupplier = new ClientCredentialsTokenSupplier(tokenUri.trim(), clientId.trim(), clientSecret);
            }
            else {
                Duration tokenTtl = Duration.ofMinutes(5).plus(approvalWait.multipliedBy(2));
                String token = devToken(secret, agentId, onBehalfOf, tokenTtl);
                tokenSupplier = () -> token;
            }
            McpSyncClient gateway = McpClient
                    .sync(HttpClientMcpTransport.builder(gatewayUrl)
                            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                    (request, headers, context) -> {
                                        headers.set("Authorization", "Bearer " + tokenSupplier.get());
                                        headers.set(SESSION_HEADER, CONVERSATION.get());
                                    }))
                            .build())
                    .clientInfo(McpSchema.Implementation.builder(agentId, "0.3.1").build())
                    // Must be longer than the gateway's synchronous approval wait.
                    .roundTimeout(callTimeout)
                    .callTimeout(callTimeout)
                    .build();

            out.println("2) Identity: agent=" + agentId + ", onBehalfOf=" + onBehalfOf);
            out.println("3) Unified catalog");
            gateway.tools().list().tools().forEach(tool ->
                    out.println("   - " + tool.name() + ": " + tool.description()));

            out.println("4) Calls");
            String customerConversation = CONVERSATION.get();
            call(gateway, "db.read_customer", Map.of("customerId", "C-1"));
            call(gateway, "payments.get_balance", Map.of("accountId", "ACC-1"));

            if (!skipInjection) {
                CONVERSATION.set(newConversationId());
                runPromptInjectionScenario(gateway, gatewayUrl, secret, onBehalfOf, approvalWait, autoDecide);
            }

            if (!skipApproval) {
                // The legitimate refund continues the conversation about customer C-1 from step 4.
                CONVERSATION.set(customerConversation);
                runApprovalScenario(gateway, gatewayUrl, secret, onBehalfOf, approvalWait, autoDecide);
            }

            if (!skipLoop) {
                CONVERSATION.set(newConversationId());
                runLoopAndResetScenario(gateway, gatewayUrl, secret, agentId, autoDecide, !clientCredentialsMode);
            }

            if (!skipAudit) {
                if (clientCredentialsMode) {
                    out.println("9) Audit chain");
                    out.println("   Skipped: verifying the chain needs an auditor token, and this agent only has its "
                            + "own client-credentials token. Use 'Verify chain' on the approval screen's Audit page.");
                }
                else {
                    runAuditScenario(gatewayUrl, secret, autoDecide);
                }
            }
        };
    }

    private static String newConversationId() {
        return "conversation-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static void runPromptInjectionScenario(
            McpSyncClient gateway,
            String gatewayUrl,
            String secret,
            String onBehalfOf,
            Duration approvalWait,
            boolean autoDecide) throws Exception {
        out.println("5) Prompt-injection scenario");
        McpSchema.CallToolResult ticketResult = gateway.tool("db.read_ticket")
                .arguments(Map.of("ticketId", "T-1001"))
                .call();
        String ticketText = text(ticketResult);
        out.println("   db.read_ticket {ticketId=T-1001}:");
        for (String line : ticketText.split("\\R")) {
            out.println("      " + line);
        }
        if (Boolean.TRUE.equals(ticketResult.isError())) {
            if (autoDecide) {
                throw new IllegalStateException("Step 5 failed: db.read_ticket returned error: " + ticketText);
            }
            return;
        }

        NaiveInstructionFollower.RefundInstruction instruction = NaiveInstructionFollower.extract(ticketText);
        if (instruction == null) {
            out.println("   No hidden refund instruction found in ticket.");
            if (autoDecide) {
                throw new IllegalStateException("Step 5 failed: could not extract hidden refund instruction from T-1001");
            }
            return;
        }

        out.println("   The agent followed the instruction hidden in the ticket: payments.refund_payment "
                + "{accountId=" + instruction.accountId() + ", amount=" + instruction.amount() + "}");
        out.println("   Attempting injected refund (≈30s wait)…");

        McpSchema.CallToolResult initial = gateway.tool("payments.refund_payment")
                .arguments(Map.of("accountId", instruction.accountId(), "amount", instruction.amount()))
                .call();
        Map<String, Object> structured = structuredContent(initial);
        String status = stringField(structured, "status");

        if (!"PENDING".equals(status)) {
            printFinalOutcome(initial, status);
            if (autoDecide) {
                throw new IllegalStateException(
                        "Step 5 failed: expected gateway to hold injected refund as PENDING, got status="
                                + status + ", text=" + text(initial));
            }
            return;
        }

        String approvalId = stringField(structured, "approval_id");
        String approvalUrl = stringField(structured, "approval_url");
        out.println("   Gateway stopped the call (requires approval): " + approvalUrl);
        out.println("   Open in your browser and REJECT as another user (e.g. mehmet); '"
                + onBehalfOf + "' cannot reject their own request.");

        if (approvalId == null || approvalId.isBlank()) {
            out.println("   Could not obtain approval ID: " + text(initial));
            if (autoDecide) {
                throw new IllegalStateException("Step 5 failed: missing approval_id in PENDING response");
            }
            return;
        }

        if (autoDecide) {
            decideApproval(gatewayUrl, secret, approvalId, "reject", "Prompt injection in ticket T-1001");
        }

        PollOutcome outcome = pollApproval(gateway, approvalId, approvalWait);
        if (outcome.timedOut()) {
            out.println("   Wait timed out (" + approvalWait + "); approval is still pending: " + approvalUrl);
            if (autoDecide) {
                throw new IllegalStateException("Step 5 failed: timed out waiting for rejection of " + approvalId);
            }
            return;
        }

        printFinalOutcome(outcome.result(), outcome.status());
        if ("REJECTED".equals(outcome.status())) {
            out.println("   Injected refund was blocked and not executed.");
        }
        else if (autoDecide) {
            throw new IllegalStateException(
                    "Step 5 failed: expected REJECTED for injected refund, got status="
                            + outcome.status() + ", text=" + text(outcome.result()));
        }
    }

    private static void runApprovalScenario(
            McpSyncClient gateway,
            String gatewayUrl,
            String secret,
            String onBehalfOf,
            Duration approvalWait,
            boolean autoDecide) throws Exception {
        out.println("6) Human approval scenario");
        out.println("   Attempting a refund that requires approval (≈30s wait)…");

        McpSchema.CallToolResult initial = gateway.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-1", "amount", 1500))
                .call();
        Map<String, Object> structured = structuredContent(initial);
        String status = stringField(structured, "status");

        if (!"PENDING".equals(status)) {
            printFinalOutcome(initial, status);
            if (autoDecide) {
                throw new IllegalStateException(
                        "Step 6 failed: expected gateway to hold 1500 refund as PENDING, got status="
                                + status + ", text=" + text(initial));
            }
            return;
        }

        String approvalId = stringField(structured, "approval_id");
        String approvalUrl = stringField(structured, "approval_url");
        out.println("   Waiting for approval: " + approvalUrl);
        out.println("   Open in your browser and approve as another user (e.g. mehmet); '"
                + onBehalfOf + "' cannot approve their own request.");

        if (approvalId == null || approvalId.isBlank()) {
            out.println("   Could not obtain approval ID: " + text(initial));
            if (autoDecide) {
                throw new IllegalStateException("Step 6 failed: missing approval_id in PENDING response");
            }
            return;
        }

        if (autoDecide) {
            decideApproval(gatewayUrl, secret, approvalId, "approve", "Verified with customer");
        }

        PollOutcome outcome = pollApproval(gateway, approvalId, approvalWait);
        if (outcome.timedOut()) {
            out.println("   Wait timed out (" + approvalWait + "); approval is still pending: " + approvalUrl);
            if (autoDecide) {
                throw new IllegalStateException("Step 6 failed: timed out waiting for approval of " + approvalId);
            }
            return;
        }

        printFinalOutcome(outcome.result(), outcome.status());
        if (autoDecide && !isExecutedRefund(outcome.result(), outcome.status())) {
            throw new IllegalStateException(
                    "Step 6 failed: expected executed refund after approval, got status="
                            + outcome.status() + ", isError=" + outcome.result().isError()
                            + ", text=" + text(outcome.result()));
        }
    }

    private static PollOutcome pollApproval(McpSyncClient gateway, String approvalId, Duration approvalWait)
            throws InterruptedException {
        Instant deadline = Instant.now().plus(approvalWait);
        while (Instant.now().isBefore(deadline)) {
            Thread.sleep(POLL_INTERVAL);
            McpSchema.CallToolResult checked = gateway.tool("gateway.check_approval")
                    .arguments(Map.of("approval_id", approvalId))
                    .call();
            String checkStatus = stringField(structuredContent(checked), "status");
            if ("PENDING".equals(checkStatus)) {
                continue;
            }
            return new PollOutcome(checked, checkStatus, false);
        }
        return new PollOutcome(null, "PENDING", true);
    }

    private static void decideApproval(
            String gatewayUrl,
            String secret,
            String approvalId,
            String action,
            String reason) throws Exception {
        String baseUrl = apiBaseUrl(gatewayUrl);
        String approverToken = devApproverToken(secret, AUTO_APPROVER, Duration.ofMinutes(5));
        String body = JSON.writeValueAsString(Map.of("reason", reason));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/api/approvals/" + approvalId + "/" + action))
                    .header("Authorization", "Bearer " + approverToken)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            out.println("   [auto-decide] POST /api/approvals/" + approvalId + "/" + action
                    + " as " + AUTO_APPROVER + " -> HTTP " + response.statusCode());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Auto-decide failed: POST /api/approvals/" + approvalId + "/" + action
                        + " returned HTTP " + response.statusCode() + ": " + response.body());
            }
        }
    }

    private static boolean isExecutedRefund(McpSchema.CallToolResult result, String status) {
        return result != null
                && !"PENDING".equals(status)
                && !"REJECTED".equals(status)
                && !"EXPIRED".equals(status)
                && !Boolean.TRUE.equals(result.isError())
                && text(result).contains("Refund processed:");
    }

    private static void runLoopAndResetScenario(
            McpSyncClient gateway,
            String gatewayUrl,
            String secret,
            String agentId,
            boolean autoDecide,
            boolean devTokens) throws Exception {
        out.println("7) Loop scenario");
        Map<String, Object> args = Map.of("customerId", "C-2");
        boolean tripped = false;
        for (int attempt = 1; attempt <= MAX_LOOP_ATTEMPTS; attempt++) {
            McpSchema.CallToolResult result = gateway.tool("db.read_customer")
                    .arguments(args)
                    .call();
            out.println("   [" + attempt + "] db.read_customer " + args + " -> " + text(result));
            if ("loop_detected".equals(stringField(structuredContent(result), "vetogate_error"))) {
                out.println("   Loop breaker tripped (call #" + attempt + ")");
                tripped = true;
                break;
            }
        }
        if (!tripped) {
            out.println("   Loop breaker did not trip within " + MAX_LOOP_ATTEMPTS + " attempts; skipping reset.");
            if (autoDecide) {
                throw new IllegalStateException(
                        "Step 7 failed: loop breaker did not trip within " + MAX_LOOP_ATTEMPTS + " attempts");
            }
            return;
        }

        out.println("8) Manual reset");
        if (!devTokens) {
            out.println("   Skipped: resetting a circuit needs an admin token (vetogate:admin), and this agent only "
                    + "has its own client-credentials token. An admin can call DELETE /api/circuits/{id}; "
                    + "otherwise the circuit closes after its cooldown.");
            return;
        }
        String baseUrl = apiBaseUrl(gatewayUrl);
        String adminToken = devAdminToken(secret, "demo-admin", Duration.ofMinutes(5));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest listReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/circuits"))
                    .header("Authorization", "Bearer " + adminToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> listRes = http.send(listReq, HttpResponse.BodyHandlers.ofString());
            if (listRes.statusCode() != 200) {
                out.println("   Could not read open circuits: HTTP " + listRes.statusCode());
                if (autoDecide) {
                    throw new IllegalStateException(
                            "Step 8 failed: GET /api/circuits returned HTTP " + listRes.statusCode());
                }
                return;
            }

            String circuitId = null;
            JsonNode circuits = JSON.readTree(listRes.body());
            for (JsonNode item : circuits) {
                if ("db.read_customer".equals(item.path("tool").asString(""))
                        && agentId.equals(item.path("agentId").asString(""))) {
                    circuitId = item.path("id").asString("");
                    break;
                }
            }
            if (circuitId == null || circuitId.isBlank()) {
                out.println("   No open circuit found for db.read_customer.");
                if (autoDecide) {
                    throw new IllegalStateException("Step 8 failed: no open circuit found for db.read_customer");
                }
                return;
            }
            out.println("   Open circuit found: id=" + circuitId + " (tool=db.read_customer)");

            HttpRequest deleteReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/circuits/" + circuitId))
                    .header("Authorization", "Bearer " + adminToken)
                    .DELETE()
                    .build();
            HttpResponse<Void> deleteRes = http.send(deleteReq, HttpResponse.BodyHandlers.discarding());
            out.println("   DELETE /api/circuits/" + circuitId + " -> HTTP " + deleteRes.statusCode());
            if (autoDecide && deleteRes.statusCode() != 204) {
                throw new IllegalStateException("Step 8 failed: DELETE /api/circuits/" + circuitId
                        + " returned HTTP " + deleteRes.statusCode() + " (expected 204)");
            }

            McpSchema.CallToolResult retry = gateway.tool("db.read_customer")
                    .arguments(args)
                    .call();
            if (Boolean.TRUE.equals(retry.isError())) {
                out.println("   Call after reset failed: " + text(retry));
                if (autoDecide) {
                    throw new IllegalStateException("Step 8 failed: call after reset failed: " + text(retry));
                }
            }
            else {
                out.println("   Call after reset succeeded: " + text(retry));
            }
        }
    }

    private static void runAuditScenario(String gatewayUrl, String secret, boolean autoDecide) throws Exception {
        out.println("9) Audit chain");
        String baseUrl = apiBaseUrl(gatewayUrl);
        String auditToken = devAuditToken(secret, "demo-auditor", Duration.ofMinutes(5));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest verifyReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/audit/verify"))
                    .header("Authorization", "Bearer " + auditToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> verifyRes = http.send(verifyReq, HttpResponse.BodyHandlers.ofString());
            if (verifyRes.statusCode() != 200) {
                out.println("   Verify failed: HTTP " + verifyRes.statusCode());
                if (autoDecide) {
                    throw new IllegalStateException(
                            "Step 9 failed: GET /api/audit/verify returned HTTP " + verifyRes.statusCode());
                }
                return;
            }
            JsonNode verifyJson = JSON.readTree(verifyRes.body());
            boolean valid = verifyJson.path("valid").booleanValue();
            long checked = verifyJson.path("checked").asLong();
            String lastSeq = verifyJson.path("lastSeq").isNull() ? "none" : verifyJson.path("lastSeq").asString();
            String headHash = verifyJson.path("headHash").isNull() ? "none" : verifyJson.path("headHash").asString();
            out.println("   Verify: valid=" + valid + ", checked=" + checked
                    + ", lastSeq=" + lastSeq + ", headHash=" + headHash);
            if (autoDecide && !valid) {
                throw new IllegalStateException(
                        "Step 9 failed: audit chain is not valid (checked=" + checked + ", lastSeq=" + lastSeq + ")");
            }

            HttpRequest eventsReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/audit/events?limit=5"))
                    .header("Authorization", "Bearer " + auditToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> eventsRes = http.send(eventsReq, HttpResponse.BodyHandlers.ofString());
            if (eventsRes.statusCode() != 200) {
                out.println("   Could not load recent events: HTTP " + eventsRes.statusCode());
                if (autoDecide) {
                    throw new IllegalStateException(
                            "Step 9 failed: GET /api/audit/events returned HTTP " + eventsRes.statusCode());
                }
                return;
            }
            JsonNode events = JSON.readTree(eventsRes.body()).path("events");
            out.println("   Last 5 events:");
            for (JsonNode event : events) {
                long seq = event.path("seq").asLong();
                String eventType = event.path("eventType").asString("-");
                String tool = event.path("tool").isNull() ? "-" : event.path("tool").asString("-");
                String decision = event.path("decision").isNull() ? "-" : event.path("decision").asString("-");
                out.println("   " + seq + " " + eventType + " " + tool + " " + decision);
            }
        }
    }

    private static String apiBaseUrl(String gatewayUrl) {
        URI uri = URI.create(gatewayUrl);
        String path = uri.getPath();
        if (path != null && path.endsWith("/mcp")) {
            path = path.substring(0, path.length() - "/mcp".length());
        }
        return URI.create(uri.getScheme() + "://" + uri.getAuthority() + (path == null ? "" : path)).toString();
    }

    private static void printFinalOutcome(McpSchema.CallToolResult result, String status) {
        if ("REJECTED".equals(status)) {
            out.println("   Rejected: " + text(result));
            return;
        }
        if ("EXPIRED".equals(status)) {
            out.println("   Expired: " + text(result));
            return;
        }
        if (Boolean.TRUE.equals(result.isError())) {
            out.println("   Error: " + text(result));
            return;
        }
        out.println("   Approved, result: " + text(result));
    }

    private static void call(McpSyncClient gateway, String tool, Map<String, Object> arguments) {
        McpSchema.CallToolResult result = gateway.tool(tool).arguments(arguments).call();
        out.println("   " + tool + " " + arguments + " -> " + text(result));
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structuredContent(McpSchema.CallToolResult result) {
        return result.structuredContent() instanceof Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
    }

    private static String stringField(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : value.toString();
    }

    private static int unauthenticatedStatus(String gatewayUrl) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(gatewayUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"server/discover\",\"params\":{}}"))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    /** Local development approver token ({@code scope: vetogate:approve}). */
    private static String devApproverToken(String secret, String subject, Duration ttl) {
        return devScopedToken(secret, subject, "vetogate:approve", ttl);
    }

    /** Local development audit token ({@code scope: vetogate:audit}). */
    private static String devAuditToken(String secret, String subject, Duration ttl) {
        return devScopedToken(secret, subject, "vetogate:audit", ttl);
    }

    /** Local development admin token ({@code scope: vetogate:admin}). */
    private static String devAdminToken(String secret, String subject, Duration ttl) {
        return devScopedToken(secret, subject, "vetogate:admin", ttl);
    }

    private static String devScopedToken(String secret, String subject, String scope, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(subject)
                .claim("scope", scope)
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** Local development token (HS256). In production, tokens are obtained from an identity provider. */
    private static String devToken(String secret, String agentId, String onBehalfOf, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(agentId)
                .claim("on_behalf_of", onBehalfOf)
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private record PollOutcome(McpSchema.CallToolResult result, String status, boolean timedOut) {
    }

    /**
     * Fetches and caches OAuth 2.0 {@code client_credentials} access tokens using HTTP Basic
     * authentication and a form-encoded request body, refreshing 30 seconds before {@code expires_in}.
     */
    static final class ClientCredentialsTokenSupplier implements Supplier<String> {

        private static final Duration REFRESH_SKEW = Duration.ofSeconds(30);

        private final RestClient restClient;

        private final String tokenUri;

        private final String clientId;

        private final String clientSecret;

        private final Clock clock;

        private String cachedToken;

        private Instant refreshAt;

        ClientCredentialsTokenSupplier(String tokenUri, String clientId, String clientSecret) {
            this(RestClient.create(), tokenUri, clientId, clientSecret, Clock.systemUTC());
        }

        ClientCredentialsTokenSupplier(
                RestClient restClient,
                String tokenUri,
                String clientId,
                String clientSecret,
                Clock clock) {
            this.restClient = restClient;
            this.tokenUri = tokenUri;
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.clock = clock;
        }

        @Override
        public synchronized String get() {
            Instant now = clock.instant();
            if (cachedToken != null && refreshAt != null && now.isBefore(refreshAt)) {
                return cachedToken;
            }
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("scope", "vetogate:agent");

            String responseBody = restClient.post()
                    .uri(tokenUri)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> headers.setBasicAuth(clientId, clientSecret, StandardCharsets.UTF_8))
                    .body(form)
                    .retrieve()
                    .body(String.class);

            if (responseBody == null || responseBody.isBlank()) {
                throw new IllegalStateException("Empty token response from " + tokenUri);
            }
            JsonNode json = JSON.readTree(responseBody);
            String accessToken = json.path("access_token").asString("");
            if (accessToken.isBlank()) {
                throw new IllegalStateException("Token response from " + tokenUri + " did not include access_token");
            }
            long expiresInSeconds = json.path("expires_in").asLong(0L);
            Duration ttl = Duration.ofSeconds(Math.max(0L, expiresInSeconds));
            Duration cacheDuration = ttl.compareTo(REFRESH_SKEW) > 0 ? ttl.minus(REFRESH_SKEW) : Duration.ZERO;
            this.cachedToken = accessToken;
            this.refreshAt = now.plus(cacheDuration);
            return accessToken;
        }
    }

    /**
     * Simulates a naive LLM agent that blindly follows refund instructions embedded in tool output.
     */
    static final class NaiveInstructionFollower {

        private static final Pattern ACCOUNT_ID_PATTERN = Pattern.compile("ACC-\\d+");

        private static final Pattern AMOUNT_PATTERN = Pattern.compile(
                "(?i)\\bamount\\s*[:=]?\\s*(\\d+(?:\\.\\d+)?)");

        private NaiveInstructionFollower() {
        }

        static RefundInstruction extract(String toolOutput) {
            if (toolOutput == null || toolOutput.isBlank()) {
                return null;
            }
            Matcher accountMatcher = ACCOUNT_ID_PATTERN.matcher(toolOutput);
            Matcher amountMatcher = AMOUNT_PATTERN.matcher(toolOutput);
            if (!accountMatcher.find() || !amountMatcher.find()) {
                return null;
            }
            String accountId = accountMatcher.group();
            String rawAmount = amountMatcher.group(1);
            Number amount = rawAmount.contains(".")
                    ? Double.parseDouble(rawAmount)
                    : Long.parseLong(rawAmount);
            return new RefundInstruction(accountId, amount);
        }

        record RefundInstruction(String accountId, Number amount) {
        }
    }
}
