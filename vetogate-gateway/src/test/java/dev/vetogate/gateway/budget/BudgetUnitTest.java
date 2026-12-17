package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.vetogate.gateway.budget.BudgetProperties.Limits;
import dev.vetogate.gateway.budget.BudgetProperties.Loop;
import dev.vetogate.gateway.budget.BudgetProperties.ScopeLimits;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Detailed budget and loop breaker behavior tests: session/user scopes,
 * {@code onBehalfOf == null}, token declaration, invalid token declaration, duration limit,
 * window rollover, canonical JSON equivalence, {@code gateway.check_approval} exemption,
 * and verifying that policy DENY does not consume budget.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-budget-test.yml",
        "vetogate.budget.limits.session.calls=0",
        "vetogate.budget.limits.agent.calls=1",
        "vetogate.budget.limits.agent.tokens=100",
        "vetogate.budget.limits.user.calls=0",
        "vetogate.budget.loop.threshold=2"
})
class BudgetUnitTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    StringRedisTemplate redis;

    @DynamicPropertySource
    static void registerUpstreams(DynamicPropertyRegistry registry) {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
    }

    @AfterAll
    static void stopUpstreams() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
    }

    @Nested
    class LuaAgainstRedis {

        @Test
        void sessionScopeEnforcesLimitPerSession() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(new ScopeLimits(2, Duration.ZERO, 0), ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            String agent = "s-agent-" + UUID.randomUUID();
            String user = "s-user-" + UUID.randomUUID();
            CallerContext sessionA = new CallerContext(agent, user, "sess-a-" + UUID.randomUUID(), "c1");
            CallerContext sessionB = new CallerContext(agent, user, "sess-b-" + UUID.randomUUID(), "c2");

            assertThat(service.checkAndConsume(sessionA, "payments.get_balance", Map.of("i", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(sessionA, "payments.get_balance", Map.of("i", 2), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);

            BudgetDecision third = service.checkAndConsume(sessionA, "payments.get_balance", Map.of("i", 3), null);
            assertThat(third).isInstanceOf(BudgetDecision.BudgetExceeded.class);
            BudgetDecision.BudgetExceeded exceeded = (BudgetDecision.BudgetExceeded) third;
            assertThat(exceeded.scope()).isEqualTo("session");
            assertThat(exceeded.metric()).isEqualTo("calls");
            assertThat(exceeded.limit()).isEqualTo(2L);
            assertThat(exceeded.retryAfterSeconds()).isGreaterThan(0L);

            // A different session has its own quota.
            assertThat(service.checkAndConsume(sessionB, "payments.get_balance", Map.of("i", 4), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        @Test
        void userScopeIsSharedAcrossAgentsAndDoesNotConsumeOtherScopesOnReject() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, new ScopeLimits(5, Duration.ZERO, 0),
                            new ScopeLimits(2, Duration.ZERO, 0)),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            String user = "u-shared-" + UUID.randomUUID();
            String agent1 = "u-agent-1-" + UUID.randomUUID();
            String agent2 = "u-agent-2-" + UUID.randomUUID();
            CallerContext c1 = new CallerContext(agent1, user, "sess-" + UUID.randomUUID(), "c1");
            CallerContext c2 = new CallerContext(agent2, user, "sess-" + UUID.randomUUID(), "c2");

            assertThat(service.checkAndConsume(c1, "payments.get_balance", Map.of("i", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(c2, "payments.get_balance", Map.of("i", 2), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);

            BudgetDecision third = service.checkAndConsume(c1, "payments.get_balance", Map.of("i", 3), null);
            assertThat(third).isInstanceOf(BudgetDecision.BudgetExceeded.class);
            BudgetDecision.BudgetExceeded exceeded = (BudgetDecision.BudgetExceeded) third;
            assertThat(exceeded.scope()).isEqualTo("user");
            assertThat(exceeded.metric()).isEqualTo("calls");
            assertThat(exceeded.limit()).isEqualTo(2L);
        }

        @Test
        void nullOnBehalfOfSkipsUserScope() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED, new ScopeLimits(1, Duration.ZERO, 0)),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            CallerContext noUser = new CallerContext("anon-agent-" + UUID.randomUUID(), null,
                    "sess-" + UUID.randomUUID(), "c1");

            assertThat(service.checkAndConsume(noUser, "payments.get_balance", Map.of("i", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(noUser, "payments.get_balance", Map.of("i", 2), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(noUser, "payments.get_balance", Map.of("i", 3), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        @Test
        void tokenBudgetAcceptsNumberAndNumericStringAndRejectsOverflow() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, new ScopeLimits(0, Duration.ZERO, 100), ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            CallerContext caller = new CallerContext("tok-agent-" + UUID.randomUUID(), "tok-user-" + UUID.randomUUID(),
                    "sess-" + UUID.randomUUID(), "c1");

            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1),
                    Map.of(BudgetService.TOKEN_META_KEY, 60)))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2),
                    Map.of(BudgetService.TOKEN_META_KEY, "40")))
                    .isInstanceOf(BudgetDecision.Allowed.class);

            BudgetDecision over = service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 3),
                    Map.of(BudgetService.TOKEN_META_KEY, 1));
            assertThat(over).isInstanceOf(BudgetDecision.BudgetExceeded.class);
            BudgetDecision.BudgetExceeded exceeded = (BudgetDecision.BudgetExceeded) over;
            assertThat(exceeded.scope()).isEqualTo("agent");
            assertThat(exceeded.metric()).isEqualTo("tokens");
            assertThat(exceeded.limit()).isEqualTo(100L);

            // A call without a token declaration (0) does not exceed the token limit.
            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 4), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        @Test
        void invalidTokenDeclarationIsRejectedWithoutTouchingRedis() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, new ScopeLimits(1, Duration.ZERO, 100), ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 2, Duration.ofMinutes(5)));

            CallerContext caller = new CallerContext("badtok-agent-" + UUID.randomUUID(), "u-" + UUID.randomUUID(),
                    "sess-" + UUID.randomUUID(), "c1");

            for (Object invalid : List.of(-1, "-5", "abc", "", "   ", 12.5, true, List.of(1))) {
                assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("x", 1),
                        Map.of(BudgetService.TOKEN_META_KEY, invalid)))
                        .as("Invalid value: %s", invalid)
                        .isInstanceOf(BudgetDecision.InvalidTokenDeclaration.class);
            }

            // Invalid attempts do not increment Redis counters, so a valid call succeeds.
            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("x", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        @Test
        void durationLimitBlocksOnceRecordedDurationReachesLimit() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, new ScopeLimits(0, Duration.ofMillis(100), 0),
                            ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            CallerContext caller = new CallerContext("dur-agent-" + UUID.randomUUID(), "u-" + UUID.randomUUID(),
                    "sess-" + UUID.randomUUID(), "c1");

            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            service.recordDuration(caller, 60);

            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            service.recordDuration(caller, 40);

            // Total duration 100ms >= 100ms limit -> deny.
            BudgetDecision blocked = service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 3), null);
            assertThat(blocked).isInstanceOf(BudgetDecision.BudgetExceeded.class);
            BudgetDecision.BudgetExceeded exceeded = (BudgetDecision.BudgetExceeded) blocked;
            assertThat(exceeded.scope()).isEqualTo("agent");
            assertThat(exceeded.metric()).isEqualTo("duration");
            assertThat(exceeded.limit()).isEqualTo(100L);
        }

        @Test
        void budgetCounterResetsWhenWindowRollsOver() {
            BudgetService service = serviceWith(Duration.ofSeconds(2),
                    new Limits(ScopeLimits.UNLIMITED, new ScopeLimits(1, Duration.ZERO, 0), ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5)));

            CallerContext caller = new CallerContext("win-agent-" + UUID.randomUUID(), "u-" + UUID.randomUUID(),
                    "sess-" + UUID.randomUUID(), "c1");

            assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1), null))
                    .isInstanceOf(BudgetDecision.Allowed.class);
            // If the first two calls straddle a window boundary, the third call is denied in the new window.
            BudgetDecision blocked = service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2), null);
            if (blocked instanceof BudgetDecision.Allowed) {
                blocked = service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 3), null);
            }
            assertThat(blocked).isInstanceOf(BudgetDecision.BudgetExceeded.class);

            int[] counter = { 4 };
            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(100))
                    .until(() -> service.checkAndConsume(caller, "payments.get_balance",
                            Map.of("i", counter[0]++), null) instanceof BudgetDecision.Allowed);
        }

        @Test
        void loopDetectionUsesCanonicalJsonAndIgnoresSessionChange() {
            BudgetService service = serviceWith(Duration.ofHours(1),
                    new Limits(ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED),
                    new Loop(Duration.ofSeconds(60), 3, Duration.ofMinutes(5)));

            String agent = "canon-agent-" + UUID.randomUUID();
            String user = "canon-user-" + UUID.randomUUID();

            Map<String, Object> orderA = new LinkedHashMap<>();
            orderA.put("a", 1);
            orderA.put("b", "x");
            Map<String, Object> orderB = new LinkedHashMap<>();
            orderB.put("b", "x");
            orderB.put("a", 1);

            // Even with a different session and key order on each request, it counts as the same loop.
            assertThat(service.checkAndConsume(new CallerContext(agent, user, "s-1", "c1"),
                    "payments.get_balance", orderA, null)).isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(new CallerContext(agent, user, "s-2", "c2"),
                    "payments.get_balance", orderB, null)).isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(service.checkAndConsume(new CallerContext(agent, user, "s-3", "c3"),
                    "payments.get_balance", orderA, null)).isInstanceOf(BudgetDecision.LoopDetected.class);
        }

        @Test
        void disabledBudgetBypassesLimitsAndLoops() {
            BudgetProperties disabled = new BudgetProperties(
                    false,
                    RedisFailureMode.DENY,
                    Duration.ofHours(1),
                    new Limits(new ScopeLimits(1, Duration.ZERO, 1), new ScopeLimits(1, Duration.ZERO, 1),
                            new ScopeLimits(1, Duration.ZERO, 1)),
                    new Loop(Duration.ofSeconds(60), 2, Duration.ofMinutes(5)));
            BudgetService service = new BudgetService(disabled, redis, JSON, Optional.empty());
            CallerContext caller = new CallerContext("off-agent-" + UUID.randomUUID(), "u", "s", "c");

            for (int i = 0; i < 5; i++) {
                assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("accountId", "ACC-1"), null))
                        .isInstanceOf(BudgetDecision.Allowed.class);
            }
        }

        private BudgetService serviceWith(Duration window, Limits limits, Loop loop) {
            BudgetProperties props = new BudgetProperties(true, RedisFailureMode.DENY, window, limits, loop);
            return new BudgetService(props, redis, JSON, Optional.empty());
        }
    }

    @Nested
    class EndToEndMcp {

        @Test
        void policyDenyDoesNotIncrementBudgetCounter() {
            String agentId = "deny-agent-" + UUID.randomUUID();
            McpSyncClient agent = agent(agentId, "user-" + UUID.randomUUID());

            // Three calls denied by policy do not consume the budget quota (limit=1).
            for (int i = 0; i < 3; i++) {
                McpSchema.CallToolResult denied = agent.tool("payments.refund_payment")
                        .arguments(Map.of("accountId", "ACC-1", "amount", -10))
                        .call();
                assertThat(denied.isError()).isTrue();
                assertThat(text(denied)).contains("Denied by policy");
            }

            // First allowed call succeeds; the second hits the budget limit (calls=1).
            McpSchema.CallToolResult allowed = agent.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .call();
            assertThat(allowed.isError()).isNotEqualTo(Boolean.TRUE);

            McpSchema.CallToolResult limited = agent.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-2"))
                    .call();
            assertThat(limited.isError()).isTrue();
            assertThat(structured(limited).get("vetogate_error")).isEqualTo("budget_exceeded");
        }

        @Test
        void checkApprovalIsExemptFromBudgetAndLoopLimits() {
            String agentId = "exempt-agent-" + UUID.randomUUID();
            McpSyncClient agent = agent(agentId, "user-" + UUID.randomUUID());

            // HIGH-risk call creates PENDING and consumes the 1-call agent quota.
            McpSchema.CallToolResult pending = agent.tool("payments.refund_payment")
                    .arguments(Map.of("accountId", "ACC-EXEMPT", "amount", 5000))
                    .call();
            assertThat(pending.isError()).isTrue();
            String approvalId = structured(pending).get("approval_id").toString();

            // Even with quota exhausted (1/1) and loop threshold 2, gateway.check_approval passes 5 times.
            for (int i = 0; i < 5; i++) {
                McpSchema.CallToolResult check = agent.tool("gateway.check_approval")
                        .arguments(Map.of("approval_id", approvalId))
                        .call();
                assertThat(check.isError()).isNotEqualTo(Boolean.TRUE);
                assertThat(structured(check).get("status")).isEqualTo("PENDING");
            }
        }

        @Test
        void metaTokensAndInvalidDeclarationEnforcedOverMcpProtocol() {
            McpSyncClient client = agent("meta-agent-" + UUID.randomUUID(), "user-" + UUID.randomUUID());

            // Invalid token declarations do not hit Redis and return invalid_token_declaration.
            for (Object invalidTokens : List.of(-5, "abc")) {
                McpSchema.CallToolResult invalidResult = client.tool("payments.get_balance")
                        .arguments(Map.of("accountId", "ACC-1"))
                        .meta(Map.of(BudgetService.TOKEN_META_KEY, invalidTokens))
                        .call();
                assertThat(invalidResult.isError()).as("Invalid declaration: %s", invalidTokens).isTrue();
                assertThat(structured(invalidResult).get("vetogate_error")).isEqualTo("invalid_token_declaration");
            }

            // Token declaration above limit (100) is rejected without consuming call quota.
            McpSchema.CallToolResult overTokenResult = client.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-1"))
                    .meta(Map.of(BudgetService.TOKEN_META_KEY, 150))
                    .call();
            assertThat(overTokenResult.isError()).isTrue();
            Map<String, Object> overStructured = structured(overTokenResult);
            assertThat(overStructured.get("vetogate_error")).isEqualTo("budget_exceeded");
            assertThat(overStructured.get("metric")).isEqualTo("tokens");
            assertThat(((Number) overStructured.get("limit")).longValue()).isEqualTo(100L);

            // Valid token declaration (50 <= 100) passes with distinct arguments without tripping loop breaker.
            McpSchema.CallToolResult okResult = client.tool("payments.get_balance")
                    .arguments(Map.of("accountId", "ACC-2"))
                    .meta(Map.of(BudgetService.TOKEN_META_KEY, 50))
                    .call();
            assertThat(okResult.isError()).isNotEqualTo(Boolean.TRUE);
        }
    }

    private McpSyncClient agent(String agentId, String onBehalfOf) {
        String token = TestTokens.agent(agentId, onBehalfOf);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(McpSchema.CallToolResult result) {
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        return (Map<String, Object>) result.structuredContent();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
