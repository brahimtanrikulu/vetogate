package dev.vetogate.demoagent;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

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
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Demo agent: connects to the gateway, demonstrates rejection of an unauthenticated
 * request, lists the unified catalog, calls one tool from each of two upstreams, and runs
 * an end-to-end human approval scenario with a high-risk refund call.
 * <p>
 * No real LLM is used; the MCP calls an agent would make are invoked sequentially.
 */
@SpringBootApplication
public class DemoAgentApplication {

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(3);

    private static final int MAX_LOOP_ATTEMPTS = 10;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Writes UTF-8 regardless of the console code page (matching logs). */
    private static final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true,
            StandardCharsets.UTF_8);

    public static void main(String[] args) {
        SpringApplication.run(DemoAgentApplication.class, args);
    }

    @Bean
    ApplicationRunner demo(
            @Value("${vetogate.demo.gateway-url}") String gatewayUrl,
            @Value("${vetogate.demo.dev-hmac-secret}") String secret,
            @Value("${vetogate.demo.agent-id}") String agentId,
            @Value("${vetogate.demo.on-behalf-of}") String onBehalfOf,
            @Value("${vetogate.demo.skip-approval:false}") boolean skipApproval,
            @Value("${vetogate.demo.skip-loop:false}") boolean skipLoop,
            @Value("${vetogate.demo.skip-audit:false}") boolean skipAudit,
            @Value("${vetogate.demo.approval-wait:5m}") Duration approvalWait,
            @Value("${vetogate.demo.call-timeout:90s}") Duration callTimeout) {
        return args -> {
            out.println("1) Request without token");
            out.println("   HTTP " + unauthenticatedStatus(gatewayUrl) + " (expected: 401)");

            Duration tokenTtl = Duration.ofMinutes(5).plus(approvalWait);
            String token = devToken(secret, agentId, onBehalfOf, tokenTtl);
            McpSyncClient gateway = McpClient
                    .sync(HttpClientMcpTransport.builder(gatewayUrl)
                            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                    (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                            .build())
                    .clientInfo(McpSchema.Implementation.builder(agentId, "0.1.0").build())
                    // Must be longer than the gateway's synchronous approval wait.
                    .roundTimeout(callTimeout)
                    .callTimeout(callTimeout)
                    .build();

            out.println("2) Identity: agent=" + agentId + ", onBehalfOf=" + onBehalfOf);
            out.println("3) Unified catalog");
            gateway.tools().list().tools().forEach(tool ->
                    out.println("   - " + tool.name() + ": " + tool.description()));

            out.println("4) Calls");
            call(gateway, "db.read_customer", Map.of("customerId", "C-1"));
            call(gateway, "payments.get_balance", Map.of("accountId", "ACC-1"));

            if (!skipApproval) {
                runApprovalScenario(gateway, onBehalfOf, approvalWait);
            }

            if (!skipLoop) {
                runLoopAndResetScenario(gateway, gatewayUrl, secret, agentId);
            }

            if (!skipAudit) {
                runAuditScenario(gatewayUrl, secret);
            }
        };
    }

    private static void runApprovalScenario(McpSyncClient gateway, String onBehalfOf, Duration approvalWait)
            throws InterruptedException {
        out.println("5) Human approval scenario");
        out.println("   Attempting a refund that requires approval (≈30s wait)…");

        McpSchema.CallToolResult initial = gateway.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-1", "amount", 1500))
                .call();
        Map<String, Object> structured = structuredContent(initial);
        String status = stringField(structured, "status");

        if (!"PENDING".equals(status)) {
            printFinalOutcome(initial, status);
            return;
        }

        String approvalId = stringField(structured, "approval_id");
        String approvalUrl = stringField(structured, "approval_url");
        out.println("   Waiting for approval: " + approvalUrl);
        out.println("   Open in your browser and approve as another user (e.g. mehmet); '"
                + onBehalfOf + "' cannot approve their own request.");

        if (approvalId == null || approvalId.isBlank()) {
            out.println("   Could not obtain approval ID: " + text(initial));
            return;
        }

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
            printFinalOutcome(checked, checkStatus);
            return;
        }
        out.println("   Wait timed out (" + approvalWait + "); approval is still pending: " + approvalUrl);
    }

    private static void runLoopAndResetScenario(
            McpSyncClient gateway,
            String gatewayUrl,
            String secret,
            String agentId) throws Exception {
        out.println("6) Loop scenario");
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
            return;
        }

        out.println("7) Manual reset");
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
                return;
            }
            out.println("   Open circuit found: id=" + circuitId + " (tool=db.read_customer)");

            HttpRequest deleteReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/circuits/" + circuitId))
                    .header("Authorization", "Bearer " + adminToken)
                    .DELETE()
                    .build();
            HttpResponse<Void> deleteRes = http.send(deleteReq, HttpResponse.BodyHandlers.discarding());
            out.println("   DELETE /api/circuits/" + circuitId + " -> HTTP " + deleteRes.statusCode());

            McpSchema.CallToolResult retry = gateway.tool("db.read_customer")
                    .arguments(args)
                    .call();
            if (Boolean.TRUE.equals(retry.isError())) {
                out.println("   Call after reset failed: " + text(retry));
            }
            else {
                out.println("   Call after reset succeeded: " + text(retry));
            }
        }
    }

    private static void runAuditScenario(String gatewayUrl, String secret) throws Exception {
        out.println("8) Audit chain");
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
                return;
            }
            JsonNode verifyJson = JSON.readTree(verifyRes.body());
            boolean valid = verifyJson.path("valid").booleanValue();
            long checked = verifyJson.path("checked").asLong();
            String lastSeq = verifyJson.path("lastSeq").isNull() ? "none" : verifyJson.path("lastSeq").asString();
            String headHash = verifyJson.path("headHash").isNull() ? "none" : verifyJson.path("headHash").asString();
            out.println("   Verify: valid=" + valid + ", checked=" + checked
                    + ", lastSeq=" + lastSeq + ", headHash=" + headHash);

            HttpRequest eventsReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/audit/events?limit=5"))
                    .header("Authorization", "Bearer " + auditToken)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> eventsRes = http.send(eventsReq, HttpResponse.BodyHandlers.ofString());
            if (eventsRes.statusCode() != 200) {
                out.println("   Could not load recent events: HTTP " + eventsRes.statusCode());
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

    /** Local development audit token ({@code scope: vetogate:audit}). */
    private static String devAuditToken(String secret, String subject, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(subject)
                .claim("scope", "vetogate:audit")
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .build();
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    /** Local development admin token ({@code scope: vetogate:admin}). */
    private static String devAdminToken(String secret, String subject, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(subject)
                .claim("scope", "vetogate:admin")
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
}
