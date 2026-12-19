package dev.vetogate.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Verifies that the trace started by the agent reaches the upstreams: the HTTP upstream receives a
 * W3C {@code traceparent} header, and the stdio upstream receives {@code traceparent} in the
 * request {@code _meta}, both with the agent's trace ID and a new parent span ID.
 * <p>
 * Spring Boot only sets up trace propagation when tracing export is on (the {@code otel} profile);
 * {@link AutoConfigureTracing} turns it on for this test.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "vetogate.policy.location=classpath:policy-tracing-test.yml",
                // application.yml turns export off; propagation follows it.
                "management.tracing.export.enabled=true"
        })
@AutoConfigureTracing
@ActiveProfiles("test")
@Import({PostgresTestConfig.class, RedisTestConfig.class})
class UpstreamTracePropagationTest {

    private static final String AGENT_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private static final String AGENT_SPAN_ID = "00f067aa0ba902b7";

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        payments = TestUpstreams.startPayments();
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
        registry.add("vetogate.upstreams.db.command", TestUpstreams::javaCommand);
        List<String> args = TestUpstreams.customersStdioArgs();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            registry.add("vetogate.upstreams.db.args[" + i + "]", () -> arg);
        }
    }

    @AfterAll
    static void stopUpstream() {
        if (payments != null) {
            payments.close();
        }
    }

    @Test
    void upstreamReceivesTheAgentsTraceId() {
        TestUpstreams.SeenTraceParents seen = payments.getBean(TestUpstreams.SeenTraceParents.class);
        int before = seen.values().size();

        McpSchema.CallToolResult result = agent().tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);

        List<String> received = seen.values().subList(before, seen.values().size());
        assertThat(received).isNotEmpty();
        String traceParent = received.getLast();
        assertThat(traceParent).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");
        String[] parts = traceParent.split("-");
        assertThat(parts[1]).isEqualTo(AGENT_TRACE_ID);
        assertThat(parts[2]).isNotEqualTo(AGENT_SPAN_ID);
    }

    @Test
    void stdioUpstreamReceivesTheTraceInMeta() {
        McpSchema.CallToolResult result = agent().tool("db.trace_context").arguments(Map.of()).call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);

        String text = ((McpSchema.TextContent) result.content().getFirst()).text();
        assertThat(text).containsPattern("traceparent=00-" + AGENT_TRACE_ID + "-[0-9a-f]{16}-0[01];");
        assertThat(text).doesNotContain("traceparent=00-" + AGENT_TRACE_ID + "-" + AGENT_SPAN_ID);
        assertThat(text).contains("baggage=null").doesNotContain("secret-value");
    }

    @Test
    void traceContextSentOnlyInMetaIsContinued() {
        String metaTraceId = "0af7651916cd43dd8448eb211c80319c";
        String metaSpanId = "b7ad6b7169203331";
        TestUpstreams.SeenTraceParents seen = payments.getBean(TestUpstreams.SeenTraceParents.class);
        int before = seen.values().size();

        McpSchema.CallToolResult result = agent(false).tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .meta(Map.of("traceparent", "00-" + metaTraceId + "-" + metaSpanId + "-01",
                        "baggage", "user-id=secret-value"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);

        List<String> received = seen.values().subList(before, seen.values().size());
        assertThat(received).isNotEmpty();
        String[] parts = received.getLast().split("-");
        assertThat(parts[1]).isEqualTo(metaTraceId);
        assertThat(parts[2]).isNotEqualTo(metaSpanId);
    }

    @Test
    void malformedMetaTraceContextIsIgnored() {
        TestUpstreams.SeenTraceParents seen = payments.getBean(TestUpstreams.SeenTraceParents.class);
        int before = seen.values().size();

        McpSchema.CallToolResult result = agent().tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .meta(Map.of("traceparent", "00-" + "0".repeat(32) + "-b7ad6b7169203331-01"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);

        List<String> received = seen.values().subList(before, seen.values().size());
        assertThat(received.getLast().split("-")[1]).isEqualTo(AGENT_TRACE_ID);
    }

    @Test
    void baggageFromTheAgentIsNotPassedOn() {
        assertThat(MicrometerTraceHeaders.isTraceContextHeader("traceparent")).isTrue();
        assertThat(MicrometerTraceHeaders.isTraceContextHeader("tracestate")).isTrue();
        assertThat(MicrometerTraceHeaders.isTraceContextHeader("X-B3-TraceId")).isTrue();
        assertThat(MicrometerTraceHeaders.isTraceContextHeader("baggage")).isFalse();
        assertThat(MicrometerTraceHeaders.isTraceContextHeader("user-id")).isFalse();
    }

    private McpSyncClient agent() {
        return agent(true);
    }

    private McpSyncClient agent(boolean traceHeader) {
        String token = TestTokens.agent("trace-agent");
        String traceParent = "00-" + AGENT_TRACE_ID + "-" + AGENT_SPAN_ID + "-01";
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) -> {
                            headers.set("Authorization", "Bearer " + token);
                            if (traceHeader) {
                                headers.set("traceparent", traceParent);
                            }
                            headers.set("baggage", "user-id=secret-value");
                        }))
                        .build())
                .clientInfo(McpSchema.Implementation.builder("trace-agent", "0.0.1").build())
                .build();
    }
}
