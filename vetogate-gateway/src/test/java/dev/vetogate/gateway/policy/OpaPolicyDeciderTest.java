package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Unit tests for {@link OpaPolicyDecider} against a local fake OPA HTTP server. */
class OpaPolicyDeciderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);

    @Test
    void allowLowReturnsAllowLowAndPrefixesOpaPolicyVersion() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, """
                    {
                      "result": {
                        "effect": "allow",
                        "risk": "LOW",
                        "rule_id": "read-only",
                        "reason": "Read-only tools",
                        "policy_version": "2026-12-17.1"
                      }
                    }
                    """);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "fallback");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                    Map.of("accountId", "ACC-1"), null, Risk.LOW);

            assertThat(opa.lastPath()).isEqualTo("/v1/data/vetogate/decision");
            assertThat(decision.effect()).isEqualTo(Effect.ALLOW);
            assertThat(decision.risk()).isEqualTo(Risk.LOW);
            assertThat(decision.ruleId()).isEqualTo("read-only");
            assertThat(decision.reason()).isEqualTo("Read-only tools");
            assertThat(decision.policyVersion()).isEqualTo("opa:2026-12-17.1");
        }
    }

    @Test
    void allowWithoutRiskDefaultsToMediumAndFallsBackToVersionLabel() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, """
                    {
                      "result": {
                        "effect": "allow",
                        "rule_id": "standard-op"
                      }
                    }
                    """);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "custom-label");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "ops.run", Map.of(), null, Risk.LOW);

            assertThat(decision.effect()).isEqualTo(Effect.ALLOW);
            assertThat(decision.risk()).isEqualTo(Risk.MEDIUM);
            assertThat(decision.ruleId()).isEqualTo("standard-op");
            assertThat(decision.reason()).isNotBlank();
            assertThat(decision.policyVersion()).isEqualTo("opa:custom-label");
            assertThat(decider.policyVersion()).isEqualTo("opa:custom-label");
        }
    }

    @Test
    void denyAlwaysMapsToDenyHigh() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, """
                    {
                      "result": {
                        "effect": "deny",
                        "risk": "LOW",
                        "rule_id": "no-delete",
                        "reason": "Delete tools are prohibited",
                        "policy_version": "v2"
                      }
                    }
                    """);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "opa");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "db.delete_customer",
                    Map.of("customerId", "C-1"), null, Risk.LOW);

            assertThat(decision.effect()).isEqualTo(Effect.DENY);
            assertThat(decision.risk()).isEqualTo(Risk.HIGH);
            assertThat(decision.ruleId()).isEqualTo("no-delete");
            assertThat(decision.reason()).isEqualTo("Delete tools are prohibited");
            assertThat(decision.policyVersion()).isEqualTo("opa:v2");
        }
    }

    @Test
    void pinFloorRaisesLowRiskToHigh() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, """
                    {
                      "result": {
                        "effect": "allow",
                        "risk": "LOW",
                        "rule_id": "read-only"
                      }
                    }
                    """);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "opa");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                    Map.of(), null, Risk.HIGH);

            assertThat(decision.effect()).isEqualTo(Effect.ALLOW);
            assertThat(decision.risk()).isEqualTo(Risk.HIGH);
        }
    }

    @Test
    void evaluateSendsExpectedInputJsonIncludingNullAnnotationsAndEmptyArguments() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, """
                    {"result":{"effect":"allow","risk":"LOW"}}
                    """);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "opa");
            McpSchema.ToolAnnotations partialAnnotations = JSON.readValue(
                    "{\"readOnlyHint\":false,\"destructiveHint\":true}",
                    McpSchema.ToolAnnotations.class);

            decider.evaluate(
                    new CallerContext("agent-7", "ayse", "sess-42", "corr-99"),
                    "payments.refund_payment",
                    Map.of("accountId", "ACC-1", "amount", 1500),
                    partialAnnotations,
                    Risk.MEDIUM);

            JsonNode root = JSON.readTree(opa.lastBody());
            JsonNode input = root.get("input");
            assertThat(input).isNotNull();
            assertThat(input.path("caller").path("agent_id").asString()).isEqualTo("agent-7");
            assertThat(input.path("caller").path("on_behalf_of").asString()).isEqualTo("ayse");
            assertThat(input.path("caller").path("session_id").asString()).isEqualTo("sess-42");
            assertThat(input.path("caller").path("correlation_id").asString()).isEqualTo("corr-99");
            assertThat(input.path("tool").asString()).isEqualTo("payments.refund_payment");
            assertThat(input.path("arguments").path("accountId").asString()).isEqualTo("ACC-1");
            assertThat(input.path("arguments").path("amount").asInt()).isEqualTo(1500);
            JsonNode annotations = input.get("annotations");
            assertThat(annotations.get("read_only").booleanValue()).isFalse();
            assertThat(annotations.get("destructive").booleanValue()).isTrue();
            assertThat(annotations.has("idempotent")).isTrue();
            assertThat(annotations.get("idempotent").isNull()).isTrue();
            assertThat(annotations.has("open_world")).isTrue();
            assertThat(annotations.get("open_world").isNull()).isTrue();
            assertThat(input.path("pin_floor").asString()).isEqualTo("MEDIUM");

            // Null arguments, null annotations, null onBehalfOf, null pinFloor.
            decider.evaluate(new CallerContext("agent-7", null, "sess-42", "corr-100"),
                    "payments.get_balance", null, null, null);

            JsonNode nullCaseInput = JSON.readTree(opa.lastBody()).get("input");
            assertThat(nullCaseInput.path("caller").has("on_behalf_of")).isTrue();
            assertThat(nullCaseInput.path("caller").get("on_behalf_of").isNull()).isTrue();
            assertThat(nullCaseInput.get("arguments").isObject()).isTrue();
            assertThat(nullCaseInput.get("arguments").size()).isZero();
            JsonNode nullAnnotations = nullCaseInput.get("annotations");
            assertThat(nullAnnotations.has("read_only")).isTrue();
            assertThat(nullAnnotations.get("read_only").isNull()).isTrue();
            assertThat(nullAnnotations.has("destructive")).isTrue();
            assertThat(nullAnnotations.get("destructive").isNull()).isTrue();
            assertThat(nullAnnotations.has("idempotent")).isTrue();
            assertThat(nullAnnotations.get("idempotent").isNull()).isTrue();
            assertThat(nullAnnotations.has("open_world")).isTrue();
            assertThat(nullAnnotations.get("open_world").isNull()).isTrue();
            assertThat(nullCaseInput.path("pin_floor").asString()).isEqualTo("LOW");
        }
    }

    @Test
    void undefinedDocumentReturnsFailClosedDeny() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, "{}");
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "v-label");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "unknown.tool", Map.of(), null, Risk.LOW);

            assertFailClosed(decision, "opa:v-label");
        }
    }

    @Test
    void http500ReturnsFailClosedDeny() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(500, "{\"code\":\"internal_error\"}");
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "v-label");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                    Map.of(), null, Risk.LOW);

            assertFailClosed(decision, "opa:v-label");
            assertThat(decision.reason()).contains("500");
        }
    }

    @Test
    void slowResponseBeyondTimeoutReturnsFailClosedDeny() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respondWith((exchange, body) -> {
                try {
                    Thread.sleep(600);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                FakeOpaServer.sendJson(exchange, 200, "{\"result\":{\"effect\":\"allow\",\"risk\":\"LOW\"}}");
            });
            OpaPolicyDecider decider = decider(opa.baseUrl(), Duration.ofMillis(120), "v-label");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                    Map.of(), null, Risk.LOW);

            assertFailClosed(decision, "opa:v-label");
            assertThat(decision.reason()).contains("timeout");
        }
    }

    @Test
    void connectionErrorReturnsFailClosedDeny() throws Exception {
        String closedUrl;
        try (FakeOpaServer opa = new FakeOpaServer()) {
            closedUrl = opa.baseUrl();
        }
        OpaPolicyDecider decider = decider(closedUrl, Duration.ofMillis(500), "v-label");

        Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                Map.of(), null, Risk.LOW);

        assertFailClosed(decision, "opa:v-label");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not-valid-json",
            "[]",
            "{\"result\":true}",
            "{\"result\":{}}",
            "{\"result\":{\"effect\":\"permit\",\"risk\":\"LOW\"}}",
            "{\"result\":{\"effect\":\"allow\",\"risk\":\"CRITICAL\"}}",
            "{\"result\":{\"effect\":\"allow\",\"risk\":123}}",
            "{\"result\":{\"effect\":\"deny\",\"risk\":\"BOGUS\"}}"
    })
    void malformedOrInvalidDecisionPayloadReturnsFailClosedDeny(String payload) throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            opa.respond(200, payload);
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "v-label");

            Decision decision = decider.evaluate(caller("agent-1", "ayse"), "payments.get_balance",
                    Map.of(), null, Risk.LOW);

            assertFailClosed(decision, "opa:v-label");
        }
    }

    @Test
    void isVisibleReturnsTrueOnlyForBooleanTrueAndFalseOnFalseUndefinedOrError() throws Exception {
        try (FakeOpaServer opa = new FakeOpaServer()) {
            OpaPolicyDecider decider = decider(opa.baseUrl(), DEFAULT_TIMEOUT, "opa");
            CallerContext caller = caller("agent-1", "ayse");

            opa.respond(200, "{\"result\":true}");
            assertThat(decider.isVisible(caller, "payments.get_balance")).isTrue();
            assertThat(opa.lastPath()).isEqualTo("/v1/data/vetogate/visible");
            JsonNode visibleInput = JSON.readTree(opa.lastBody()).get("input");
            assertThat(visibleInput.path("caller").path("agent_id").asString()).isEqualTo("agent-1");
            assertThat(visibleInput.path("caller").path("on_behalf_of").asString()).isEqualTo("ayse");
            assertThat(visibleInput.path("tool").asString()).isEqualTo("payments.get_balance");

            opa.respond(200, "{\"result\":false}");
            assertThat(decider.isVisible(caller, "db.delete_customer")).isFalse();

            opa.respond(200, "{}");
            assertThat(decider.isVisible(caller, "unknown.tool")).isFalse();

            opa.respond(200, "{\"result\":\"true\"}");
            assertThat(decider.isVisible(caller, "payments.get_balance")).isFalse();

            opa.respond(500, "{\"code\":\"internal_error\"}");
            assertThat(decider.isVisible(caller, "payments.get_balance")).isFalse();

            opa.respond(200, "not-json");
            assertThat(decider.isVisible(caller, "payments.get_balance")).isFalse();
        }
    }

    @Test
    void isVisibleReturnsFalseOnConnectionError() throws Exception {
        String closedUrl;
        try (FakeOpaServer opa = new FakeOpaServer()) {
            closedUrl = opa.baseUrl();
        }
        OpaPolicyDecider decider = decider(closedUrl, Duration.ofMillis(500), "opa");

        assertThat(decider.isVisible(caller("agent-1", "ayse"), "payments.get_balance")).isFalse();
    }

    private static OpaPolicyDecider decider(String baseUrl, Duration timeout, String versionLabel) {
        PolicyProperties.Opa opaProps = new PolicyProperties.Opa(
                baseUrl,
                PolicyProperties.Opa.DEFAULT_DECISION_PATH,
                PolicyProperties.Opa.DEFAULT_VISIBLE_PATH,
                timeout,
                versionLabel);
        return new OpaPolicyDecider(opaProps, Map.of(), JSON);
    }

    private static CallerContext caller(String agentId, String onBehalfOf) {
        return new CallerContext(agentId, onBehalfOf, "session-0001", "corr-0001");
    }

    private static void assertFailClosed(Decision decision, String expectedVersion) {
        assertThat(decision.effect()).isEqualTo(Effect.DENY);
        assertThat(decision.risk()).isEqualTo(Risk.HIGH);
        assertThat(decision.ruleId()).isNull();
        assertThat(decision.reason()).startsWith("OPA decision unavailable:");
        assertThat(decision.policyVersion()).isEqualTo(expectedVersion);
    }

    @FunctionalInterface
    private interface ExchangeHandler {

        void handle(HttpExchange exchange, String requestBody) throws IOException;
    }

    private static final class FakeOpaServer implements AutoCloseable {

        private final HttpServer server;

        private final AtomicReference<String> lastPath = new AtomicReference<>();

        private final AtomicReference<String> lastBody = new AtomicReference<>();

        private final AtomicReference<ExchangeHandler> handler = new AtomicReference<>();

        FakeOpaServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            this.server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                lastPath.set(exchange.getRequestURI().getPath());
                lastBody.set(body);
                ExchangeHandler current = handler.get();
                if (current == null) {
                    sendJson(exchange, 404, "{}");
                }
                else {
                    current.handle(exchange, body);
                }
            });
            this.server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void respond(int status, String body) {
            handler.set((exchange, req) -> sendJson(exchange, status, body));
        }

        void respondWith(ExchangeHandler customHandler) {
            handler.set(customHandler);
        }

        String lastPath() {
            return lastPath.get();
        }

        String lastBody() {
            return lastBody.get();
        }

        @Override
        public void close() {
            server.stop(0);
        }

        static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        }
    }
}
