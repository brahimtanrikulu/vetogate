package dev.vetogate.gateway.approval;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

/**
 * Yeni {@code PENDING} onay oluştuğunda yapılandırılmış webhook adresine asenkron bildirim gönderir.
 * <p>
 * Çağrı argümanları hassas olabileceği için webhook gövdesine <b>eklenmez</b>.
 * İstek başarısız olursa yalnız WARN loglanır; onay akışı bozulmaz.
 */
@Component
public class ApprovalWebhookClient {

    public static final String SIGNATURE_HEADER = "X-Vetogate-Signature";

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(ApprovalWebhookClient.class);

    private final ApprovalProperties properties;

    private final JsonMapper jsonMapper;

    private final HttpClient httpClient;

    public ApprovalWebhookClient(ApprovalProperties properties, JsonMapper jsonMapper) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .build();
    }

    /** Webhook adresi tanımlıysa sanal thread üzerinde asenkron bildirim gönderir. */
    public void notifyPending(Approval approval) {
        if (properties.webhookUrl() == null || properties.webhookUrl().isBlank()) {
            return;
        }
        Thread.startVirtualThread(() -> deliver(approval));
    }

    /** Testlerden de çağrılabilen senkron gönderim; hatalar yakalanır ve WARN loglanır. */
    void deliver(Approval approval) {
        String url = properties.webhookUrl();
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            PendingWebhookPayload payload = new PendingWebhookPayload(
                    "approval.pending",
                    approval.id().toString(),
                    approval.tool(),
                    approval.agentId(),
                    approval.onBehalfOf(),
                    approval.ruleId(),
                    approval.policyVersion(),
                    approval.expiresAt(),
                    properties.approvalUrl(approval.id()));
            byte[] body = jsonMapper.writeValueAsBytes(payload);

            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url.trim()))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));

            String secret = properties.webhookSecret();
            if (secret != null && !secret.isBlank()) {
                request.header(SIGNATURE_HEADER, "sha256=" + hmacSha256Hex(secret, body));
            }

            HttpResponse<Void> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Onay webhook'u başarısız HTTP kodu döndü: approval_id={} status={} url={}",
                        approval.id(), response.statusCode(), url);
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Onay webhook'u kesildi: approval_id={} url={}", approval.id(), url);
        }
        catch (Exception e) {
            log.warn("Onay webhook'u gönderilemedi: approval_id={} url={} hata={}",
                    approval.id(), url, e.toString());
        }
    }

    static String hmacSha256Hex(String secret, byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    private record PendingWebhookPayload(
            @JsonProperty("event") String event,
            @JsonProperty("approval_id") String approvalId,
            @JsonProperty("tool") String tool,
            @JsonProperty("agent_id") String agentId,
            @JsonProperty("on_behalf_of") String onBehalfOf,
            @JsonProperty("rule_id") String ruleId,
            @JsonProperty("policy_version") String policyVersion,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("approval_url") String approvalUrl) {
    }
}
