package dev.vetogate.demoagent;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
 * kataloğu listeler ve iki ayrı upstream'den birer araç çağırır.
 * <p>
 * Gerçek bir LLM yok; ajanın yapacağı MCP çağrıları sırayla yapılır.
 */
@SpringBootApplication
public class DemoAgentApplication {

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
            @Value("${vetogate.demo.on-behalf-of}") String onBehalfOf) {
        return args -> {
            out.println("1) Token'sız istek");
            out.println("   HTTP " + unauthenticatedStatus(gatewayUrl) + " (beklenen: 401)");

            String token = devToken(secret, agentId, onBehalfOf);
            McpSyncClient gateway = McpClient
                    .sync(HttpClientMcpTransport.builder(gatewayUrl)
                            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                    (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                            .build())
                    .clientInfo(McpSchema.Implementation.builder(agentId, "0.1.0").build())
                    .build();

            out.println("2) Kimlik: ajan=" + agentId + ", adına=" + onBehalfOf);
            out.println("3) Birleşik katalog");
            gateway.tools().list().tools().forEach(tool ->
                    out.println("   - " + tool.name() + ": " + tool.description()));

            out.println("4) Çağrılar");
            call(gateway, "db.read_customer", Map.of("customerId", "C-1"));
            call(gateway, "payments.get_balance", Map.of("accountId", "ACC-1"));
        };
    }

    private static void call(McpSyncClient gateway, String tool, Map<String, Object> arguments) {
        McpSchema.CallToolResult result = gateway.tool(tool).arguments(arguments).call();
        String text = result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
        out.println("   " + tool + " " + arguments + " -> " + text);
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
    private static String devToken(String secret, String agentId, String onBehalfOf) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(agentId)
                .claim("on_behalf_of", onBehalfOf)
                .audience(List.of("vetogate"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build();
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return new NimbusJwtEncoder(new ImmutableSecret<>(key))
                .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
