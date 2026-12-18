package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import dev.vetogate.gateway.budget.BudgetProperties.Limits;
import dev.vetogate.gateway.budget.BudgetProperties.Loop;
import dev.vetogate.gateway.budget.BudgetProperties.ScopeLimits;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.ActiveProfiles;

/**
 * Verifies that {@link KeySharding#TENANT} checks session, agent and user scopes in one atomic
 * Lua call, and that {@link KeySharding#SCOPE} keeps the per-scope check with rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class BudgetKeyShardingTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Loop HIGH_LOOP_THRESHOLD = new Loop(Duration.ofSeconds(60), 1000, Duration.ofMinutes(5));

    @Autowired
    RedisConnectionFactory connectionFactory;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void tenantShardingRejectsInOneScriptCallWithoutTouchingAnyCounter() {
        RecordingRedis recording = new RecordingRedis(connectionFactory);
        BudgetService service = new BudgetService(
                properties(KeySharding.TENANT, new ScopeLimits(10, Duration.ZERO, 0),
                        new ScopeLimits(10, Duration.ZERO, 0), new ScopeLimits(1, Duration.ZERO, 0)),
                recording, JSON, Optional.empty());
        CallerContext caller = caller("user-" + UUID.randomUUID());

        assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1), null))
                .isInstanceOf(BudgetDecision.Allowed.class);
        recording.clear();

        BudgetDecision rejected = service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2), null);

        assertThat(rejected).isInstanceOfSatisfying(BudgetDecision.BudgetExceeded.class,
                exceeded -> assertThat(exceeded.scope()).isEqualTo("user"));
        // One loop-breaker call and one budget call; no rollback calls.
        assertThat(recording.invocations()).hasSize(2);
        List<String> budgetKeys = recording.invocations().get(1);
        assertThat(budgetKeys).hasSize(9).allMatch(key -> key.startsWith("vg:{b}:"));
        assertThat(calls(KeySharding.TENANT, "session", caller.sessionId())).isEqualTo("1");
        assertThat(calls(KeySharding.TENANT, "agent", caller.agentId())).isEqualTo("1");
        assertThat(calls(KeySharding.TENANT, "user", caller.onBehalfOf())).isEqualTo("1");
    }

    @Test
    void tenantShardingNeverLetsRejectedCallsStealSharedAgentBudget() throws Exception {
        int agentLimit = 20;
        BudgetService service = new BudgetService(
                properties(KeySharding.TENANT, new ScopeLimits(0, Duration.ZERO, 0),
                        new ScopeLimits(agentLimit, Duration.ZERO, 0), new ScopeLimits(1, Duration.ZERO, 0)),
                redis, JSON, Optional.empty());
        String agent = "agent-" + UUID.randomUUID();
        String blockedUser = "blocked-" + UUID.randomUUID();
        assertThat(service.checkAndConsume(caller(agent, blockedUser), "payments.get_balance", Map.of("i", 0), null))
                .isInstanceOf(BudgetDecision.Allowed.class);

        // 200 calls for the exhausted user race 19 calls from fresh users for the last 19 agent slots.
        List<Callable<BudgetDecision>> calls = new ArrayList<>();
        for (int i = 1; i <= 200; i++) {
            int n = i;
            calls.add(() -> service.checkAndConsume(
                    caller(agent, blockedUser), "payments.get_balance", Map.of("i", n), null));
        }
        List<Callable<BudgetDecision>> freshCalls = new ArrayList<>();
        for (int i = 1; i < agentLimit; i++) {
            freshCalls.add(() -> service.checkAndConsume(
                    caller(agent, "fresh-" + UUID.randomUUID()), "payments.get_balance", Map.of("f", 1), null));
        }
        List<Callable<BudgetDecision>> all = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            all.add(calls.get(i));
            if (i % 10 == 0 && i / 10 < freshCalls.size()) {
                all.add(freshCalls.get(i / 10));
            }
        }
        assertThat(all).hasSize(200 + agentLimit - 1);

        List<BudgetDecision> decisions = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (Future<BudgetDecision> future : pool.invokeAll(all)) {
                decisions.add(future.get());
            }
        }

        long allowed = decisions.stream().filter(BudgetDecision.Allowed.class::isInstance).count();
        assertThat(allowed).as("every fresh user call fits in the agent budget").isEqualTo(agentLimit - 1);
        assertThat(decisions).filteredOn(BudgetDecision.BudgetExceeded.class::isInstance)
                .hasSize(200)
                // Once the agent budget is full, the agent scope (checked before user) rejects first.
                .allSatisfy(d -> assertThat(((BudgetDecision.BudgetExceeded) d).scope()).isIn("user", "agent"));
        assertThat(calls(KeySharding.TENANT, "agent", agent)).isEqualTo(Integer.toString(agentLimit));
    }

    @Test
    void scopeShardingChecksEachScopeSeparatelyAndRollsBack() {
        RecordingRedis recording = new RecordingRedis(connectionFactory);
        BudgetService service = new BudgetService(
                properties(KeySharding.SCOPE, new ScopeLimits(10, Duration.ZERO, 0),
                        new ScopeLimits(10, Duration.ZERO, 0), new ScopeLimits(1, Duration.ZERO, 0)),
                recording, JSON, Optional.empty());
        CallerContext caller = caller("user-" + UUID.randomUUID());

        assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1), null))
                .isInstanceOf(BudgetDecision.Allowed.class);
        recording.clear();

        assertThat(service.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2), null))
                .isInstanceOf(BudgetDecision.BudgetExceeded.class);

        // Loop, session, agent, user (rejects), then rollback of session and agent.
        assertThat(recording.invocations()).hasSize(6);
        assertThat(recording.invocations().get(1)).allMatch(key -> key.startsWith("vg:{session:"));
        assertThat(calls(KeySharding.SCOPE, "session", caller.sessionId())).isEqualTo("1");
        assertThat(calls(KeySharding.SCOPE, "agent", caller.agentId())).isEqualTo("1");
    }

    @Test
    void durationIsRecordedForEveryScopeInBothModes() {
        for (KeySharding sharding : KeySharding.values()) {
            RecordingRedis recording = new RecordingRedis(connectionFactory);
            BudgetService service = new BudgetService(
                    properties(sharding, ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED, ScopeLimits.UNLIMITED),
                    recording, JSON, Optional.empty());
            CallerContext caller = caller("user-" + UUID.randomUUID());

            service.recordDuration(caller, 42L);

            assertThat(recording.invocations()).as(sharding.name())
                    .hasSize(sharding == KeySharding.TENANT ? 1 : 3);
            for (String scope : List.of("session", "agent", "user")) {
                String id = switch (scope) {
                    case "session" -> caller.sessionId();
                    case "agent" -> caller.agentId();
                    default -> caller.onBehalfOf();
                };
                Object stored = redis.opsForHash().get(
                        BudgetService.scopeDurationKey(sharding, null, scope, BudgetService.scopeIdHash(id)), "c");
                assertThat(stored).as("%s %s", sharding, scope).isEqualTo("42");
            }
        }
    }

    private static BudgetProperties properties(
            KeySharding sharding, ScopeLimits session, ScopeLimits agent, ScopeLimits user) {
        return new BudgetProperties(true, RedisFailureMode.DENY, Duration.ofHours(1), WindowMode.FIXED,
                sharding, new Limits(session, agent, user), HIGH_LOOP_THRESHOLD);
    }

    private static CallerContext caller(String user) {
        return caller("agent-" + UUID.randomUUID(), user);
    }

    private static CallerContext caller(String agent, String user) {
        return new CallerContext(agent, user, "sess-" + UUID.randomUUID(), "corr-" + UUID.randomUUID());
    }

    private String calls(KeySharding sharding, String scope, String id) {
        String key = BudgetService.scopeKeys(sharding, null, scope, BudgetService.scopeIdHash(id)).getFirst();
        return (String) redis.opsForHash().get(key, "c");
    }

    private static final class RecordingRedis extends StringRedisTemplate {

        private final List<List<String>> invocations = new CopyOnWriteArrayList<>();

        private RecordingRedis(RedisConnectionFactory connectionFactory) {
            setConnectionFactory(connectionFactory);
            afterPropertiesSet();
        }

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            invocations.add(new ArrayList<>(keys));
            return super.execute(script, keys, args);
        }

        List<List<String>> invocations() {
            return List.copyOf(invocations);
        }

        void clear() {
            invocations.clear();
        }
    }
}
