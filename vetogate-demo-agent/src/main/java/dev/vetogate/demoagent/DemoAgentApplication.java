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
 * Örnek ajan: gateway'e bağlanır, kimliksiz isteğin reddedildiğini gösterir, birleşik
 * kataloğu listeler, iki ayrı upstream'den birer araç çağırır ve yüksek riskli bir iade
 * çağrısıyla uçtan uca insan onayı senaryosunu yürütür.
 * <p>
 * Gerçek bir LLM yok; ajanın yapacağı MCP çağrıları sırayla yapılır.
 */
@SpringBootApplication
public class DemoAgentApplication {

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(3);

    /** Konsol kod sayfasından bağımsız olarak UTF-8 yazar (loglarla aynı). */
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
            @Value("${vetogate.demo.approval-wait:5m}") Duration approvalWait,
            @Value("${vetogate.demo.call-timeout:90s}") Duration callTimeout) {
        return args -> {
            out.println("1) Token'sız istek");
            out.println("   HTTP " + unauthenticatedStatus(gatewayUrl) + " (beklenen: 401)");

            Duration tokenTtl = Duration.ofMinutes(5).plus(approvalWait);
            String token = devToken(secret, agentId, onBehalfOf, tokenTtl);
            McpSyncClient gateway = McpClient
                    .sync(HttpClientMcpTransport.builder(gatewayUrl)
                            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                    (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                            .build())
                    .clientInfo(McpSchema.Implementation.builder(agentId, "0.1.0").build())
                    // Gateway'in senkron onay beklemesinden uzun olmalı.
                    .roundTimeout(callTimeout)
                    .callTimeout(callTimeout)
                    .build();

            out.println("2) Kimlik: ajan=" + agentId + ", adına=" + onBehalfOf);
            out.println("3) Birleşik katalog");
            gateway.tools().list().tools().forEach(tool ->
                    out.println("   - " + tool.name() + ": " + tool.description()));

            out.println("4) Çağrılar");
            call(gateway, "db.read_customer", Map.of("customerId", "C-1"));
            call(gateway, "payments.get_balance", Map.of("accountId", "ACC-1"));

            if (!skipApproval) {
                runApprovalScenario(gateway, onBehalfOf, approvalWait);
            }
        };
    }

    private static void runApprovalScenario(McpSyncClient gateway, String onBehalfOf, Duration approvalWait)
            throws InterruptedException {
        out.println("5) İnsan onayı senaryosu");
        out.println("   Onaya düşecek iade deneniyor (≈30 sn bekleme)…");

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
        out.println("   Onay bekleniyor: " + approvalUrl);
        out.println("   Tarayıcıda açıp başka bir kullanıcıyla (ör. mehmet) onaylayın; '"
                + onBehalfOf + "' kendi isteğini onaylayamaz.");

        if (approvalId == null || approvalId.isBlank()) {
            out.println("   Onay kimliği alınamadı: " + text(initial));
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
        out.println("   Bekleme süresi doldu (" + approvalWait + "); onay hâlâ bekliyor: " + approvalUrl);
    }

    private static void printFinalOutcome(McpSchema.CallToolResult result, String status) {
        if ("REJECTED".equals(status)) {
            out.println("   Reddedildi: " + text(result));
            return;
        }
        if ("EXPIRED".equals(status)) {
            out.println("   Süresi doldu: " + text(result));
            return;
        }
        if (Boolean.TRUE.equals(result.isError())) {
            out.println("   Hata: " + text(result));
            return;
        }
        out.println("   Onaylandı, sonuç: " + text(result));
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

    /** Yerel geliştirme token'ı (HS256). Üretimde token kimlik sağlayıcıdan alınır. */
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
