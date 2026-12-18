package dev.vetogate.gateway.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import dev.vetogate.gateway.budget.BudgetProperties.Limits;
import dev.vetogate.gateway.budget.BudgetProperties.Loop;
import dev.vetogate.gateway.budget.BudgetProperties.ScopeLimits;
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.tenancy.TenancyProperties;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.ActiveProfiles;

/**
 * Verifies Redis Cluster single-slot hash tagging for all Lua invocations and sliding-window
 * call-limit enforcement against Testcontainers Redis.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class BudgetClusterAndSlidingWindowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> REDIS_TIME_SCRIPT = redisTimeScript();

    @Autowired
    RedisConnectionFactory connectionFactory;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void everyLuaScriptInvocationUsesKeysInSingleRedisClusterHashSlot() {
        RecordingStringRedisTemplate recordingRedis = new RecordingStringRedisTemplate(connectionFactory);
        BudgetProperties props = new BudgetProperties(
                true,
                RedisFailureMode.DENY,
                Duration.ofHours(1),
                WindowMode.SLIDING,
                new Limits(
                        new ScopeLimits(10, Duration.ZERO, 1000),
                        new ScopeLimits(10, Duration.ZERO, 1000),
                        new ScopeLimits(1, Duration.ZERO, 1000)),
                new Loop(Duration.ofSeconds(60), 3, Duration.ofMinutes(5)));

        BudgetService singleTenant = new BudgetService(props, recordingRedis, JSON, Optional.empty());
        String agent = "cluster-agent-" + UUID.randomUUID();
        String user = "cluster-user-" + UUID.randomUUID();
        CallerContext caller = new CallerContext(agent, user, "cluster-sess-" + UUID.randomUUID(), "corr-1");

        // 1) Allowed call across loop + session + agent + user scopes.
        assertThat(singleTenant.checkAndConsume(caller, "payments.get_balance", Map.of("i", 1),
                Map.of(BudgetService.TOKEN_META_KEY, 25)))
                .isInstanceOf(BudgetDecision.Allowed.class);

        // 2) Second call rejected on user scope inside the single tenant-sharded budget call.
        assertThat(singleTenant.checkAndConsume(caller, "payments.get_balance", Map.of("i", 2),
                Map.of(BudgetService.TOKEN_META_KEY, 25)))
                .isInstanceOf(BudgetDecision.BudgetExceeded.class);

        // 3) Duration recording across all scopes.
        singleTenant.recordDuration(caller, 42L);

        // 4) Multi-tenant mode also tags every key cleanly into one hash slot per invocation.
        TenancyProperties tenancy = new TenancyProperties(
                true,
                TenancyProperties.DEFAULT_CLAIM,
                Map.of("acme", new TenancyProperties.Tenant(null, List.of("payments"), null)));
        BudgetService multiTenant = new BudgetService(
                props, recordingRedis, JSON, Optional.empty(), VetogateObservations.noop(), tenancy);
        CallerContext tenantCaller = new CallerContext(
                "tenant-agent-" + UUID.randomUUID(),
                "tenant-user-" + UUID.randomUUID(),
                "tenant-sess-" + UUID.randomUUID(),
                "corr-2",
                "acme");
        assertThat(multiTenant.checkAndConsume(tenantCaller, "payments.get_balance", Map.of("i", 1), null))
                .isInstanceOf(BudgetDecision.Allowed.class);

        // 5) Scope sharding: one slot per scope, including the rollback after a user-scope rejection.
        BudgetProperties scopeProps = new BudgetProperties(
                true, RedisFailureMode.DENY, Duration.ofHours(1), WindowMode.SLIDING, KeySharding.SCOPE,
                props.limits(), props.loop());
        BudgetService scopeSharded = new BudgetService(scopeProps, recordingRedis, JSON, Optional.empty());
        CallerContext scopeCaller = new CallerContext(
                "scope-agent-" + UUID.randomUUID(),
                "scope-user-" + UUID.randomUUID(),
                "scope-sess-" + UUID.randomUUID(),
                "corr-3");
        assertThat(scopeSharded.checkAndConsume(scopeCaller, "payments.get_balance", Map.of("i", 1), null))
                .isInstanceOf(BudgetDecision.Allowed.class);
        assertThat(scopeSharded.checkAndConsume(scopeCaller, "payments.get_balance", Map.of("i", 2), null))
                .isInstanceOf(BudgetDecision.BudgetExceeded.class);
        scopeSharded.recordDuration(scopeCaller, 7L);

        List<List<String>> invocations = recordingRedis.recordedKeys();
        assertThat(invocations).isNotEmpty();
        assertThat(invocations).anyMatch(keys -> keys.size() >= 2);

        for (List<String> keys : invocations) {
            assertThat(keys).as("Every Lua invocation must declare its keys").isNotEmpty();
            Set<String> tags = keys.stream()
                    .map(BudgetClusterAndSlidingWindowTest::extractHashTag)
                    .collect(Collectors.toSet());
            assertThat(tags)
                    .as("All keys in one Lua call must share a single non-empty {...} hash tag: %s", keys)
                    .hasSize(1);
            assertThat(tags.iterator().next()).isNotBlank();

            Set<Integer> slots = keys.stream()
                    .map(BudgetClusterAndSlidingWindowTest::hashSlot)
                    .collect(Collectors.toSet());
            assertThat(slots)
                    .as("All keys in one Lua call must map to one Redis Cluster hash slot: %s", keys)
                    .hasSize(1);
        }
    }

    @Test
    void slidingModeBlocksBoundaryBurstThatFixedModeAllows() throws InterruptedException {
        Duration window = Duration.ofSeconds(4);
        long windowMs = window.toMillis();
        long limit = 4L;

        Limits limits = new Limits(
                new ScopeLimits(limit, Duration.ZERO, 0),
                ScopeLimits.UNLIMITED,
                ScopeLimits.UNLIMITED);
        Loop loop = new Loop(Duration.ofSeconds(60), 100, Duration.ofMinutes(5));

        BudgetService fixedService = new BudgetService(
                new BudgetProperties(true, RedisFailureMode.DENY, window, WindowMode.FIXED, limits, loop),
                redis, JSON, Optional.empty());
        BudgetService slidingService = new BudgetService(
                new BudgetProperties(true, RedisFailureMode.DENY, window, WindowMode.SLIDING, limits, loop),
                redis, JSON, Optional.empty());

        CallerContext fixedCaller = new CallerContext(
                "fixed-agent-" + UUID.randomUUID(), null, "fixed-sess-" + UUID.randomUUID(), "c-fixed");
        CallerContext slidingCaller = new CallerContext(
                "sliding-agent-" + UUID.randomUUID(), null, "sliding-sess-" + UUID.randomUUID(), "c-sliding");

        // Align near the end of the current 4-second Redis window (elapsed in [3200ms, 3550ms])
        // so both callers fill their quota right before the window boundary.
        long nowMs = redisTimeMs();
        long elapsed = nowMs % windowMs;
        long waitToTailMs = elapsed < 3200
                ? (3200 - elapsed)
                : (elapsed > 3550 ? (windowMs - elapsed + 3200) : 0);
        if (waitToTailMs > 0) {
            Thread.sleep(waitToTailMs);
        }
        long tailBucket = redisTimeMs() / windowMs;

        for (int i = 1; i <= limit; i++) {
            assertThat(fixedService.checkAndConsume(fixedCaller, "payments.get_balance", Map.of("i", i), null))
                    .as("Fixed mode pre-boundary call #%d", i)
                    .isInstanceOf(BudgetDecision.Allowed.class);
            assertThat(slidingService.checkAndConsume(slidingCaller, "payments.get_balance", Map.of("i", i), null))
                    .as("Sliding mode pre-boundary call #%d", i)
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        // Wait just across the boundary into the next window (~80ms into tailBucket + 1).
        long targetNextWindowMs = (tailBucket + 1) * windowMs + 80;
        long sleepToNext = targetNextWindowMs - redisTimeMs();
        if (sleepToNext > 0) {
            Thread.sleep(sleepToNext);
        }

        // Fixed window resets immediately and allows another full burst of 4 calls right after the boundary.
        for (int i = 1; i <= limit; i++) {
            assertThat(fixedService.checkAndConsume(fixedCaller, "payments.get_balance", Map.of("j", i), null))
                    .as("Fixed mode post-boundary call #%d should be allowed", i)
                    .isInstanceOf(BudgetDecision.Allowed.class);
        }

        // Sliding window carries the weighted previous-window count and blocks the boundary burst.
        BudgetDecision slidingAfterBoundary = slidingService.checkAndConsume(
                slidingCaller, "payments.get_balance", Map.of("j", 1), null);
        assertThat(slidingAfterBoundary).isInstanceOf(BudgetDecision.BudgetExceeded.class);
        BudgetDecision.BudgetExceeded exceeded = (BudgetDecision.BudgetExceeded) slidingAfterBoundary;
        assertThat(exceeded.scope()).isEqualTo("session");
        assertThat(exceeded.metric()).isEqualTo("calls");
        assertThat(exceeded.limit()).isEqualTo(limit);
        assertThat(exceeded.retryAfterSeconds()).isGreaterThanOrEqualTo(1L);

        // Once enough of the new window elapses for the previous-window weight to decay, a call succeeds.
        int[] seq = { 10 };
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> slidingService.checkAndConsume(
                        slidingCaller, "payments.get_balance", Map.of("k", seq[0]++), null)
                        instanceof BudgetDecision.Allowed);
    }

    private long redisTimeMs() {
        List<?> time = redis.execute(REDIS_TIME_SCRIPT, List.of());
        assertThat(time).hasSize(2);
        long seconds = Long.parseLong(String.valueOf(time.get(0)));
        long micros = Long.parseLong(String.valueOf(time.get(1)));
        return seconds * 1000L + (micros / 1000L);
    }

    private static String extractHashTag(String key) {
        int start = key.indexOf('{');
        if (start >= 0) {
            int end = key.indexOf('}', start + 1);
            if (end > start + 1) {
                return key.substring(start + 1, end);
            }
        }
        return "";
    }

    private static int hashSlot(String key) {
        String tag = extractHashTag(key);
        String toHash = tag.isEmpty() ? key : tag;
        return crc16(toHash.getBytes(StandardCharsets.UTF_8)) % 16384;
    }

    /** CRC16-CCITT (XMODEM, poly 0x1021, init 0x0000) matching Redis Cluster's HASH_SLOT algorithm. */
    private static int crc16(byte[] bytes) {
        int crc = 0;
        for (byte b : bytes) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x8000) != 0) {
                    crc = ((crc << 1) ^ 0x1021) & 0xFFFF;
                }
                else {
                    crc = (crc << 1) & 0xFFFF;
                }
            }
        }
        return crc;
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> redisTimeScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText("return redis.call('TIME')");
        script.setResultType(List.class);
        return script;
    }

    private static final class RecordingStringRedisTemplate extends StringRedisTemplate {

        private final List<List<String>> recordedKeys = new CopyOnWriteArrayList<>();

        private RecordingStringRedisTemplate(RedisConnectionFactory connectionFactory) {
            setConnectionFactory(connectionFactory);
            afterPropertiesSet();
        }

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            recordedKeys.add(new ArrayList<>(keys));
            return super.execute(script, keys, args);
        }

        private List<List<String>> recordedKeys() {
            return List.copyOf(recordedKeys);
        }
    }
}
