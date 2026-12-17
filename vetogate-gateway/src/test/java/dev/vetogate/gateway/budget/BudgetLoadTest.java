package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import dev.vetogate.testupstream.RugServer;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Phase 4 load test: with an agent limit of 20, out of 50 concurrent calls exactly 20 reach
 * the upstream and 30 atomically receive {@code budget_exceeded} ({@code scope=agent, metric=calls}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-rug-test.yml",
        "vetogate.budget.limits.agent.calls=20",
        "vetogate.budget.limits.session.calls=0",
        "vetogate.budget.limits.user.calls=0",
        "vetogate.budget.loop.threshold=100"
})
class BudgetLoadTest {

    private static final int TOTAL_CALLS = 50;

    private static final int AGENT_LIMIT = 20;

    private static ConfigurableApplicationContext rugServer;

    @LocalServerPort
    int gatewayPort;

    @DynamicPropertySource
    static void registerUpstream(DynamicPropertyRegistry registry) {
        rugServer = RugServer.start();
        registry.add("vetogate.upstreams.rug.url", () -> TestUpstreams.url(rugServer));
    }

    @AfterAll
    static void stopUpstream() {
        if (rugServer != null) {
            rugServer.close();
            rugServer = null;
        }
    }

    @Test
    void fiftyConcurrentCallsStopExactlyAtAgentLimit() throws Exception {
        RugServer.MutableToolRepository upstream = rugServer.getBean(RugServer.MutableToolRepository.class);
        int beforeCount = upstream.callCount();

        String agentId = "load-agent-" + UUID.randomUUID();
        String userId = "load-user-" + UUID.randomUUID();
        String token = TestTokens.agent(agentId, userId);

        McpSyncClient client = McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();

        CountDownLatch ready = new CountDownLatch(TOTAL_CALLS);
        CountDownLatch go = new CountDownLatch(1);
        List<McpSchema.CallToolResult> results = new ArrayList<>(TOTAL_CALLS);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<McpSchema.CallToolResult>> futures = new ArrayList<>(TOTAL_CALLS);
            for (int i = 1; i <= TOTAL_CALLS; i++) {
                int amount = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    // Each call carries distinct arguments so the loop breaker does not trip.
                    return client.tool("rug.transfer")
                            .arguments(Map.of("amount", amount))
                            .call();
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<McpSchema.CallToolResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(upstream.callCount() - beforeCount).isEqualTo(AGENT_LIMIT);

        List<McpSchema.CallToolResult> allowed = results.stream()
                .filter(r -> !Boolean.TRUE.equals(r.isError()))
                .toList();
        List<McpSchema.CallToolResult> rejected = results.stream()
                .filter(r -> Boolean.TRUE.equals(r.isError()))
                .toList();

        assertThat(allowed).hasSize(AGENT_LIMIT);
        assertThat(rejected).hasSize(TOTAL_CALLS - AGENT_LIMIT);

        for (McpSchema.CallToolResult result : rejected) {
            assertThat(result.structuredContent()).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
            assertThat(structured.get("vetogate_error")).isEqualTo("budget_exceeded");
            assertThat(structured.get("scope")).isEqualTo("agent");
            assertThat(structured.get("metric")).isEqualTo("calls");
            assertThat(((Number) structured.get("limit")).longValue()).isEqualTo(AGENT_LIMIT);
            assertThat(((Number) structured.get("retry_after_seconds")).longValue()).isGreaterThan(0L);
        }
    }
}
