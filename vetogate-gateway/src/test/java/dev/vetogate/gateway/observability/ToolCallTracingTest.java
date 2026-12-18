package dev.vetogate.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.micrometer.common.KeyValue;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationView;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Verifies Micrometer Observation instrumentation across a full MCP {@code tools/call}
 * lifecycle, parent-child span hierarchy, and argument redaction guarantees.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "vetogate.policy.location=classpath:policy-tracing-test.yml")
@ActiveProfiles("test")
@Import({
        PostgresTestConfig.class,
        RedisTestConfig.class,
        ToolCallTracingTest.ObservationTestConfig.class
})
class ToolCallTracingTest {

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    RecordingObservationHandler recorder;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        payments = TestUpstreams.startPayments();
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
    }

    @AfterAll
    static void stopUpstream() {
        if (payments != null) {
            payments.close();
        }
    }

    @BeforeEach
    void clearRecorder() {
        recorder.clear();
    }

    @Test
    void lowRiskCallRecordsToolCallAndChildObservations() {
        McpSchema.CallToolResult result = agent("trace-agent")
                .tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result)).contains("ACC-1 balance: 1500.00");

        List<RecordedObservation> toolCalls = recorder.byName(VetogateObservations.TOOL_CALL);
        assertThat(toolCalls).hasSize(1);
        RecordedObservation toolCall = toolCalls.getFirst();
        assertThat(toolCall.error()).isNull();
        assertThat(toolCall.lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_TOOL, "payments.get_balance")
                .containsEntry(VetogateObservations.KEY_UPSTREAM, "payments")
                .containsEntry(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_ALLOW)
                .containsEntry(VetogateObservations.KEY_RISK, "LOW");
        assertThat(toolCall.highCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_AGENT, "trace-agent")
                .containsEntry(VetogateObservations.KEY_ON_BEHALF_OF, "ayse")
                .containsEntry(VetogateObservations.KEY_RULE, "read-balance")
                .containsKey(VetogateObservations.KEY_SESSION)
                .containsKey(VetogateObservations.KEY_CORRELATION_ID);
        assertThat(toolCall.highCardinalityKeyValues().get(VetogateObservations.KEY_CORRELATION_ID))
                .matches("[0-9a-f-]{36}");
        assertThat(toolCall.highCardinalityKeyValues().get(VetogateObservations.KEY_POLICY_VERSION))
                .startsWith("2026-12-18.tracing-test");

        List<RecordedObservation> policyEvals = recorder.byName(VetogateObservations.POLICY_EVALUATE);
        assertThat(policyEvals).hasSize(1);
        assertThat(policyEvals.getFirst().parentName()).isEqualTo(VetogateObservations.TOOL_CALL);
        assertThat(policyEvals.getFirst().lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_TOOL, "payments.get_balance")
                .containsEntry(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_ALLOW)
                .containsEntry(VetogateObservations.KEY_RISK, "LOW");

        List<RecordedObservation> budgetChecks = recorder.byName(VetogateObservations.BUDGET_CHECK);
        assertThat(budgetChecks).hasSize(1);
        assertThat(budgetChecks.getFirst().parentName()).isEqualTo(VetogateObservations.TOOL_CALL);
        assertThat(budgetChecks.getFirst().lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_TOOL, "payments.get_balance")
                .containsEntry(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_ALLOW);

        List<RecordedObservation> auditAppends = recorder.byName(VetogateObservations.AUDIT_APPEND);
        assertThat(auditAppends).isNotEmpty();
        assertThat(auditAppends)
                .allSatisfy(audit -> assertThat(audit.parentName()).isEqualTo(VetogateObservations.TOOL_CALL));

        List<RecordedObservation> upstreamCalls = recorder.byName(VetogateObservations.UPSTREAM_CALL);
        assertThat(upstreamCalls).hasSize(1);
        RecordedObservation upstreamCall = upstreamCalls.getFirst();
        assertThat(upstreamCall.parentName()).isEqualTo(VetogateObservations.TOOL_CALL);
        assertThat(upstreamCall.error()).isNull();
        assertThat(upstreamCall.lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_UPSTREAM, "payments")
                .containsEntry(VetogateObservations.KEY_TOOL, "payments.get_balance")
                .containsEntry(VetogateObservations.KEY_OUTCOME, VetogateObservations.OUTCOME_SUCCESS);
    }

    @Test
    void deniedCallRecordsDenyDecisionAndSkipsUpstream() {
        McpSchema.CallToolResult result = agent("trace-agent")
                .tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-1", "amount", 5000))
                .call();

        assertThat(result.isError()).isTrue();

        List<RecordedObservation> toolCalls = recorder.byName(VetogateObservations.TOOL_CALL);
        assertThat(toolCalls).hasSize(1);
        RecordedObservation toolCall = toolCalls.getFirst();
        assertThat(toolCall.lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_TOOL, "payments.refund_payment")
                .containsEntry(VetogateObservations.KEY_UPSTREAM, "payments")
                .containsEntry(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_DENY)
                .containsEntry(VetogateObservations.KEY_RISK, "HIGH");
        assertThat(toolCall.highCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_AGENT, "trace-agent")
                .containsEntry(VetogateObservations.KEY_RULE, "deny-large-refund");

        List<RecordedObservation> policyEvals = recorder.byName(VetogateObservations.POLICY_EVALUATE);
        assertThat(policyEvals).hasSize(1);
        assertThat(policyEvals.getFirst().parentName()).isEqualTo(VetogateObservations.TOOL_CALL);
        assertThat(policyEvals.getFirst().lowCardinalityKeyValues())
                .containsEntry(VetogateObservations.KEY_DECISION, VetogateObservations.DECISION_DENY);

        List<RecordedObservation> auditAppends = recorder.byName(VetogateObservations.AUDIT_APPEND);
        assertThat(auditAppends).hasSize(1);
        assertThat(auditAppends.getFirst().parentName()).isEqualTo(VetogateObservations.TOOL_CALL);

        assertThat(recorder.byName(VetogateObservations.UPSTREAM_CALL)).isEmpty();
    }

    @Test
    void argumentValuesNeverAppearInAnyObservationKeyValue() {
        String sensitiveMarker = "SENSITIVE_ARG_MARKER_9f8e7d6c";

        agent("trace-agent")
                .tool("payments.get_balance")
                .arguments(Map.of("accountId", sensitiveMarker))
                .call();

        agent("trace-agent")
                .tool("payments.refund_payment")
                .arguments(Map.of("accountId", sensitiveMarker, "amount", 5000))
                .call();

        assertThat(recorder.byName(VetogateObservations.TOOL_CALL)).hasSize(2);
        assertThat(recorder.all()).allSatisfy(obs -> {
            if (obs.name() != null) {
                assertThat(obs.name()).doesNotContain(sensitiveMarker);
            }
            obs.lowCardinalityKeyValues().forEach((k, v) -> {
                assertThat(k).doesNotContain(sensitiveMarker);
                assertThat(v).doesNotContain(sensitiveMarker);
            });
            obs.highCardinalityKeyValues().forEach((k, v) -> {
                assertThat(k).doesNotContain(sensitiveMarker);
                assertThat(v).doesNotContain(sensitiveMarker);
            });
        });
    }

    private McpSyncClient agent(String agentId) {
        String token = TestTokens.agent(agentId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }

    record RecordedObservation(
            String name,
            Map<String, String> lowCardinalityKeyValues,
            Map<String, String> highCardinalityKeyValues,
            String parentName,
            Throwable error) {
    }

    static final class RecordingObservationHandler implements ObservationHandler<Observation.Context> {

        private final List<RecordedObservation> recorded = new CopyOnWriteArrayList<>();

        @Override
        public boolean supportsContext(Observation.Context context) {
            return true;
        }

        @Override
        public void onStop(Observation.Context context) {
            ObservationView parent = context.getParentObservation();
            String parentName = (parent != null && parent.getContextView() != null)
                    ? parent.getContextView().getName()
                    : null;
            recorded.add(new RecordedObservation(
                    context.getName(),
                    toMap(context.getLowCardinalityKeyValues()),
                    toMap(context.getHighCardinalityKeyValues()),
                    parentName,
                    context.getError()));
        }

        void clear() {
            recorded.clear();
        }

        List<RecordedObservation> all() {
            return List.copyOf(recorded);
        }

        List<RecordedObservation> byName(String name) {
            return recorded.stream()
                    .filter(obs -> name.equals(obs.name()))
                    .toList();
        }

        private static Map<String, String> toMap(KeyValues keyValues) {
            Map<String, String> map = new LinkedHashMap<>();
            for (KeyValue kv : keyValues) {
                if (kv.getKey() != null && kv.getValue() != null) {
                    map.put(kv.getKey(), kv.getValue());
                }
            }
            return Map.copyOf(map);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ObservationTestConfig {

        @Bean
        RecordingObservationHandler recordingObservationHandler() {
            return new RecordingObservationHandler();
        }
    }
}
