package dev.vetogate.gateway.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Tests for {@link ApprovalWebhookClient} payload contents, HMAC signature, and error resilience. */
class ApprovalWebhookClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void sendsSignedPendingPayloadWithoutArguments() throws Exception {
        AtomicReference<byte[]> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedSignature = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            receivedBody.set(exchange.getRequestBody().readAllBytes());
            receivedSignature.set(exchange.getRequestHeaders().getFirst(ApprovalWebhookClient.SIGNATURE_HEADER));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
            String secret = "webhook-test-secret";
            ApprovalProperties properties = new ApprovalProperties(
                    Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofSeconds(30),
                    "https://vetogate.local/approvals", url, secret);
            ApprovalWebhookClient client = new ApprovalWebhookClient(properties, JSON);

            Approval approval = sampleApproval();
            client.deliver(approval);

            byte[] rawBody = receivedBody.get();
            assertThat(rawBody).isNotNull();
            String bodyText = new String(rawBody, StandardCharsets.UTF_8);
            assertThat(bodyText).doesNotContain("secret-iban-9999");

            JsonNode payload = JSON.readTree(rawBody);
            assertThat(payload.get("event").asString()).isEqualTo("approval.pending");
            assertThat(payload.get("approval_id").asString()).isEqualTo(approval.id().toString());
            assertThat(payload.get("tool").asString()).isEqualTo("payments.refund_payment");
            assertThat(payload.get("agent_id").asString()).isEqualTo("test-agent");
            assertThat(payload.get("on_behalf_of").asString()).isEqualTo("ayse");
            assertThat(payload.get("rule_id").asString()).isEqualTo("high-value-refund");
            assertThat(payload.get("policy_version").asString()).isEqualTo("2026-12-17.1@abcdef012345");
            assertThat(payload.hasNonNull("expires_at")).isTrue();
            assertThat(payload.get("approval_url").asString())
                    .isEqualTo("https://vetogate.local/approvals/" + approval.id());
            assertThat(payload.has("arguments")).isFalse();

            String expectedSig = "sha256=" + ApprovalWebhookClient.hmacSha256Hex(secret, rawBody);
            assertThat(receivedSignature.get()).isEqualTo(expectedSig);
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void failedWebhookDeliveryDoesNotThrow() {
        ApprovalProperties properties = new ApprovalProperties(
                Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofSeconds(30),
                "http://localhost:8080/approvals", "http://127.0.0.1:1/unreachable", null);
        ApprovalWebhookClient client = new ApprovalWebhookClient(properties, JSON);

        assertThatCode(() -> client.deliver(sampleApproval())).doesNotThrowAnyException();
    }

    private static Approval sampleApproval() {
        Instant now = Instant.now();
        return new Approval(
                UUID.randomUUID(),
                "payments.refund_payment",
                "payments",
                "refund_payment",
                Map.of("accountId", "secret-iban-9999", "amount", 5000),
                "test-agent",
                "ayse",
                "session-1",
                "corr-1",
                "2026-12-17.1@abcdef012345",
                "high-value-refund",
                ApprovalStatus.PENDING,
                now,
                now.plusSeconds(900),
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);
    }
}
