package dev.vetogate.gateway.budget;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import dev.vetogate.gateway.common.CanonicalHash;
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.security.CallerContext;
import io.lettuce.core.RedisException;
import io.micrometer.observation.Observation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis-backed budget (calls, tokens, duration) and loop breaker service.
 * <p>
 * <b>Redis Cluster compatibility:</b> Every multi-key Lua invocation declares all accessed keys in
 * {@code KEYS[]} and wraps the shared identifier in a Redis hash tag ({@code {...}}) so all keys
 * touched by one script call hash to the exact same slot. A call runs:
 * <ol>
 * <li>one atomic Lua call per circuit for the loop breaker ({@code circuit} + {@code loop} keys
 * sharing {@code {<circuitTag>}}), updating the best-effort {@code circuits} listing set outside
 * the script only when a circuit trips;</li>
 * <li>the budget check, which depends on {@link KeySharding}:
 * <ul>
 * <li>{@link KeySharding#TENANT} (default): every budget counter of a tenant shares
 * {@code {<tenantBudgetTag>}}, so one Lua call checks all active scopes (session, agent, user)
 * and consumes them only when none rejects. A rejected call changes no counter.</li>
 * <li>{@link KeySharding#SCOPE}: each scope has its own {@code {<scopeTag>}} and is checked in its
 * own Lua call; when a later scope rejects, already-consumed earlier scopes are rolled back.</li>
 * </ul></li>
 * <li>recording upstream duration: one Lua call for all scopes ({@code TENANT}) or one per scope
 * ({@code SCOPE}).</li>
 * </ol>
 * <p>
 * <b>Key layout</b> (where {@code <tenantPrefix>} is empty in single-tenant mode or
 * {@code t:<tenantId>:} when multi-tenancy is enabled, and {@code <tenantBudgetTag>} is {@code b}
 * or {@code t:<tenantId>:b}):
 * <ul>
 * <li>{@code vg:{<tenantPrefix>c:<circuitId>}:circuit} — open circuit JSON payload (TTL = cooldown)</li>
 * <li>{@code vg:{<tenantPrefix>c:<circuitId>}:loop:<argsHash>} — loop counter (TTL = loop window)</li>
 * <li>{@code vg:circuits} / {@code vg:t:<tenantId>:circuits} — set of open circuit IDs for admin listing</li>
 * <li>{@code <base>calls} — Redis Hash ({@code b}, {@code c}, {@code p}) for current and previous
 * window call counts</li>
 * <li>{@code <base>tokens} — Redis Hash ({@code b}, {@code c}) for current fixed-window declared tokens</li>
 * <li>{@code <base>duration} — Redis Hash ({@code b}, {@code c}) for current fixed-window cumulative
 * upstream duration (ms)</li>
 * </ul>
 * where {@code <base>} is {@code vg:{<tenantBudgetTag>}:<scope>:<scopeHash>:} with
 * {@code TENANT} sharding and {@code vg:{<tenantPrefix><scope>:<scopeHash>}:} with {@code SCOPE}
 * sharding.
 * Keys from older layouts expire naturally via TTL without migration.
 * <p>
 * <b>Window modes:</b> Time windows are computed from Redis {@code TIME} to avoid clock skew across
 * gateway instances. {@link WindowMode#FIXED} (default) uses fixed tumbling windows for all metrics.
 * {@link WindowMode#SLIDING} applies an atomic sliding-window counter
 * ({@code prev * (1 - elapsed / window) + current}) to call limits; token and duration limits stay
 * fixed-window.
 */
@Service
public class BudgetService {

    public static final String TOKEN_META_KEY = "vetogate/tokens";

    static final String CIRCUITS_SET_KEY = "vg:circuits";

    private static final int HASH_PREFIX_LENGTH = 32;

    private static final Pattern CIRCUIT_ID_PATTERN = Pattern.compile("[0-9a-f]{32}");

    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("[0-9]+");

    private static final int SCAN_BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(BudgetService.class);

    // Atomic per-circuit check: 1) open circuit check, 2) loop counter + circuit trip.
    // KEYS[1] = vg:{<circuitTag>}:circuit, KEYS[2] = vg:{<circuitTag>}:loop:<argsHash> (same hash slot).
    private static final String CHECK_LOOP_LUA = """
            if redis.call('EXISTS', KEYS[1]) == 1 then
                local pttl = redis.call('PTTL', KEYS[1])
                local retry = pttl > 0 and math.ceil(pttl / 1000) or 1
                return {'LOOP', string.format('%.0f', retry), 'OPEN'}
            end

            local loopWindowMs = tonumber(ARGV[2])
            local loopThreshold = tonumber(ARGV[3])
            local loopCooldownMs = tonumber(ARGV[4])

            local loopCount = redis.call('INCR', KEYS[2])
            if loopCount == 1 then
                redis.call('PEXPIRE', KEYS[2], loopWindowMs)
            end
            if loopCount >= loopThreshold then
                redis.call('SET', KEYS[1], ARGV[1], 'PX', loopCooldownMs)
                return {'LOOP', string.format('%.0f', math.ceil(loopCooldownMs / 1000)), 'TRIPPED'}
            end

            return {'OK'}
            """;

    // Atomic multi-scope budget check and consumption (fixed or sliding call window; fixed tokens & duration).
    // Every scope is checked first; counters are written only when no scope rejects, so a rejected call
    // changes nothing. All KEYS must hash to one slot (KeySharding.TENANT, or one scope per call).
    // KEYS[3i-2..3i] = calls, tokens, duration keys of scope i.
    // ARGV = windowMs, windowMode, declaredTokens, then per scope: name, callsLimit, tokensLimit, durationLimitMs.
    // Returns {'OK', bucket_1, ..., bucket_n} or {'BUDGET', scope, metric, limit, retryAfterSeconds}.
    private static final String CHECK_AND_CONSUME_SCOPES_LUA = """
            local budgetWindowMs = tonumber(ARGV[1])
            local windowMode = ARGV[2]
            local declaredTokens = tonumber(ARGV[3])
            local scopeCount = math.floor(#KEYS / 3)

            local now = redis.call('TIME')
            local nowMs = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            local bucket = math.floor(nowMs / budgetWindowMs)
            local bucketStr = string.format('%.0f', bucket)
            local windowStartMs = bucket * budgetWindowMs
            local windowEndMs = (bucket + 1) * budgetWindowMs
            local elapsedMs = nowMs - windowStartMs
            local remainingMs = windowEndMs - nowMs
            if remainingMs < 1 then
                remainingMs = 1
            end
            local fixedRetryAfterStr = string.format('%.0f', math.ceil(remainingMs / 1000))

            local states = {}
            for i = 1, scopeCount do
                local callsKey = KEYS[3 * i - 2]
                local tokensKey = KEYS[3 * i - 1]
                local durationKey = KEYS[3 * i]
                local argBase = 3 + 4 * (i - 1)
                local scopeName = ARGV[argBase + 1]
                local callsLimit = tonumber(ARGV[argBase + 2])
                local tokensLimit = tonumber(ARGV[argBase + 3])
                local durationLimit = tonumber(ARGV[argBase + 4])

                local callsVals = redis.call('HMGET', callsKey, 'b', 'c', 'p')
                local savedCallBucket = tonumber(callsVals[1])
                local savedCurrCalls = tonumber(callsVals[2]) or 0
                local savedPrevCalls = tonumber(callsVals[3]) or 0

                local prevCalls = 0
                local currCalls = 0
                if savedCallBucket ~= nil then
                    if savedCallBucket == bucket then
                        currCalls = savedCurrCalls
                        prevCalls = savedPrevCalls
                    elseif savedCallBucket == bucket - 1 then
                        currCalls = 0
                        prevCalls = savedCurrCalls
                    elseif savedCallBucket > bucket then
                        currCalls = savedCurrCalls
                        prevCalls = savedPrevCalls
                    end
                end

                if callsLimit > 0 then
                    if windowMode == 'sliding' then
                        local weightNum = budgetWindowMs - elapsedMs
                        if weightNum < 0 then
                            weightNum = 0
                        end
                        local exceeded
                        if callsLimit <= 1000000000 and budgetWindowMs <= 86400000 then
                            exceeded = (prevCalls * weightNum + (currCalls + 1) * budgetWindowMs) > (callsLimit * budgetWindowMs)
                        else
                            exceeded = (prevCalls * (weightNum / budgetWindowMs) + currCalls + 1) > callsLimit
                        end
                        if exceeded then
                            local waitMs = remainingMs
                            if currCalls + 1 <= callsLimit and prevCalls > 0 then
                                local allowedPrevScaled = (callsLimit - currCalls - 1) * budgetWindowMs
                                local maxWeightNum = math.floor(allowedPrevScaled / prevCalls)
                                local neededElapsed = budgetWindowMs - maxWeightNum
                                local candidateWait = neededElapsed - elapsedMs
                                if candidateWait > 0 and candidateWait < waitMs then
                                    waitMs = candidateWait
                                end
                            end
                            if waitMs < 1 then
                                waitMs = 1
                            end
                            local slidingRetryAfterStr = string.format('%.0f', math.ceil(waitMs / 1000))
                            return {'BUDGET', scopeName, 'calls', string.format('%.0f', callsLimit), slidingRetryAfterStr}
                        end
                    else
                        if currCalls + 1 > callsLimit then
                            return {'BUDGET', scopeName, 'calls', string.format('%.0f', callsLimit), fixedRetryAfterStr}
                        end
                    end
                end

                local tokensVals = redis.call('HMGET', tokensKey, 'b', 'c')
                local savedTokenBucket = tonumber(tokensVals[1])
                local currTokens = (savedTokenBucket ~= nil and savedTokenBucket >= bucket) and (tonumber(tokensVals[2]) or 0) or 0
                if tokensLimit > 0 and (currTokens + declaredTokens > tokensLimit) then
                    return {'BUDGET', scopeName, 'tokens', string.format('%.0f', tokensLimit), fixedRetryAfterStr}
                end

                if durationLimit > 0 then
                    local durVals = redis.call('HMGET', durationKey, 'b', 'c')
                    local savedDurBucket = tonumber(durVals[1])
                    local currDuration = (savedDurBucket ~= nil and savedDurBucket >= bucket) and (tonumber(durVals[2]) or 0) or 0
                    if currDuration >= durationLimit then
                        return {'BUDGET', scopeName, 'duration', string.format('%.0f', durationLimit), fixedRetryAfterStr}
                    end
                end

                states[i] = {
                    callsKey = callsKey,
                    tokensKey = tokensKey,
                    savedCallBucket = savedCallBucket,
                    currCalls = currCalls,
                    prevCalls = prevCalls,
                    savedTokenBucket = savedTokenBucket,
                    currTokens = currTokens
                }
            end

            local callsExpireAtMs = (windowMode == 'sliding')
                    and ((bucket + 2) * budgetWindowMs + 5000)
                    or (windowEndMs + 5000)
            local result = {'OK'}
            for i = 1, scopeCount do
                local st = states[i]
                local targetCallBucketStr = (st.savedCallBucket ~= nil and st.savedCallBucket > bucket)
                        and string.format('%.0f', st.savedCallBucket)
                        or bucketStr
                redis.call('HSET', st.callsKey,
                        'b', targetCallBucketStr,
                        'c', string.format('%.0f', st.currCalls + 1),
                        'p', string.format('%.0f', st.prevCalls))
                redis.call('PEXPIREAT', st.callsKey, string.format('%.0f', callsExpireAtMs))

                if declaredTokens > 0 then
                    local targetTokenBucketStr = (st.savedTokenBucket ~= nil and st.savedTokenBucket > bucket)
                            and string.format('%.0f', st.savedTokenBucket)
                            or bucketStr
                    redis.call('HSET', st.tokensKey,
                            'b', targetTokenBucketStr,
                            'c', string.format('%.0f', st.currTokens + declaredTokens))
                    redis.call('PEXPIREAT', st.tokensKey, string.format('%.0f', windowEndMs + 5000))
                end
                result[i + 1] = targetCallBucketStr
            end
            return result
            """;

    // Best-effort rollback of a previously consumed scope when a later scope rejects the call.
    // KEYS[1] = vg:{<scopeTag>}:calls, KEYS[2] = vg:{<scopeTag>}:tokens (same hash slot).
    private static final String ROLLBACK_SCOPE_LUA = """
            local consumedBucket = tonumber(ARGV[1])
            local declaredTokens = tonumber(ARGV[2])

            local callsVals = redis.call('HMGET', KEYS[1], 'b', 'c', 'p')
            local savedCallBucket = tonumber(callsVals[1])
            if savedCallBucket ~= nil then
                if savedCallBucket == consumedBucket then
                    local curr = tonumber(callsVals[2]) or 0
                    if curr > 0 then
                        redis.call('HSET', KEYS[1], 'c', string.format('%.0f', curr - 1))
                    end
                elseif savedCallBucket == consumedBucket + 1 then
                    local prev = tonumber(callsVals[3]) or 0
                    if prev > 0 then
                        redis.call('HSET', KEYS[1], 'p', string.format('%.0f', prev - 1))
                    end
                end
            end

            if declaredTokens > 0 then
                local tokensVals = redis.call('HMGET', KEYS[2], 'b', 'c')
                local savedTokenBucket = tonumber(tokensVals[1])
                if savedTokenBucket == consumedBucket then
                    local curr = tonumber(tokensVals[2]) or 0
                    local nextVal = curr - declaredTokens
                    if nextVal < 0 then
                        nextVal = 0
                    end
                    redis.call('HSET', KEYS[2], 'c', string.format('%.0f', nextVal))
                end
            end

            return 1
            """;

    // Adds elapsed upstream duration (ms) to each given fixed-window duration counter.
    // KEYS[i] = duration key of scope i (all in one hash slot).
    private static final String RECORD_DURATION_SCOPE_LUA = """
            local budgetWindowMs = tonumber(ARGV[1])
            local durationMs = tonumber(ARGV[2])

            local now = redis.call('TIME')
            local nowMs = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            local bucket = math.floor(nowMs / budgetWindowMs)
            local bucketStr = string.format('%.0f', bucket)
            local expireAtStr = string.format('%.0f', (bucket + 1) * budgetWindowMs + 5000)

            for i = 1, #KEYS do
                local durVals = redis.call('HMGET', KEYS[i], 'b', 'c')
                local savedBucket = tonumber(durVals[1])
                local curr = (savedBucket ~= nil and savedBucket >= bucket) and (tonumber(durVals[2]) or 0) or 0
                local targetBucketStr = (savedBucket ~= nil and savedBucket > bucket)
                        and string.format('%.0f', savedBucket)
                        or bucketStr
                redis.call('HSET', KEYS[i], 'b', targetBucketStr, 'c', string.format('%.0f', curr + durationMs))
                redis.call('PEXPIREAT', KEYS[i], expireAtStr)
            end
            return 1
            """;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CHECK_LOOP_SCRIPT = script(CHECK_LOOP_LUA, List.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CHECK_AND_CONSUME_SCOPES_SCRIPT = script(
            CHECK_AND_CONSUME_SCOPES_LUA, List.class);

    private static final DefaultRedisScript<Long> ROLLBACK_SCOPE_SCRIPT = script(ROLLBACK_SCOPE_LUA, Long.class);

    private static final DefaultRedisScript<Long> RECORD_DURATION_SCOPE_SCRIPT = script(
            RECORD_DURATION_SCOPE_LUA, Long.class);

    private final BudgetProperties properties;

    private final StringRedisTemplate redis;

    private final JsonMapper jsonMapper;

    private final Clock clock;

    private final VetogateObservations observations;

    private final TenantBudgetLimits tenantLimits;

    @Autowired
    public BudgetService(
            BudgetProperties properties,
            StringRedisTemplate redis,
            JsonMapper jsonMapper,
            Optional<Clock> clock,
            VetogateObservations observations,
            TenantBudgetLimits tenantLimits) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.redis = Objects.requireNonNull(redis, "redis");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = clock.orElse(Clock.systemUTC());
        this.observations = Objects.requireNonNull(observations, "observations");
        this.tenantLimits = Objects.requireNonNull(tenantLimits, "tenantLimits");
    }

    public BudgetService(
            BudgetProperties properties,
            StringRedisTemplate redis,
            JsonMapper jsonMapper,
            Optional<Clock> clock,
            VetogateObservations observations) {
        this(properties, redis, jsonMapper, clock, observations, TenantBudgetLimits.disabled());
    }

    public BudgetService(
            BudgetProperties properties,
            StringRedisTemplate redis,
            JsonMapper jsonMapper,
            Optional<Clock> clock) {
        this(properties, redis, jsonMapper, clock, VetogateObservations.noop());
    }

    /**
     * Atomically executes circuit, loop, and budget checks.
     * <p>
     * If {@code vetogate.budget.enabled=false}, returns allowed without contacting Redis.
     * Invalid {@code vetogate/tokens} declarations are rejected without contacting Redis.
     */
    public BudgetDecision checkAndConsume(
            CallerContext caller,
            String tool,
            Map<String, Object> arguments,
            Map<String, Object> meta) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(tool, "tool");

        Observation observation = observations.budgetCheck(tool);
        return observation.observe(() -> {
            BudgetDecision decision = doCheckAndConsume(caller, tool, arguments, meta, observation);
            observation.lowCardinalityKeyValue(VetogateObservations.KEY_DECISION, budgetDecisionTag(decision));
            return decision;
        });
    }

    private BudgetDecision doCheckAndConsume(
            CallerContext caller,
            String tool,
            Map<String, Object> arguments,
            Map<String, Object> meta,
            Observation observation) {
        if (!properties.enabled()) {
            return BudgetDecision.Allowed.INSTANCE;
        }

        long declaredTokens = parseDeclaredTokens(meta);
        if (declaredTokens < 0) {
            return BudgetDecision.InvalidTokenDeclaration.INSTANCE;
        }

        String id = circuitId(caller.agentId(), caller.onBehalfOf(), tool);
        String argsHash = argsHash(arguments);
        String circuitPayload = jsonMapper.writeValueAsString(
                new CircuitPayload(caller.agentId(), caller.onBehalfOf(), tool, clock.instant()));

        String effectiveTenant = effectiveTenant(caller.tenantId());
        BudgetProperties.Limits limits = tenantLimits.resolveLimits(effectiveTenant, properties.limits());
        BudgetProperties.Loop loop = properties.loop();

        List<String> loopScriptKeys = loopKeys(effectiveTenant, id, argsHash);
        List<ScopeCheck> scopes = buildScopeChecks(properties.keySharding(), effectiveTenant, caller, limits);
        String windowMsStr = Long.toString(properties.window().toMillis());
        String windowModeArg = properties.windowMode() == WindowMode.SLIDING ? "sliding" : "fixed";
        String declaredTokensStr = Long.toString(declaredTokens);

        try {
            List<?> rawLoop = redis.execute(
                    CHECK_LOOP_SCRIPT,
                    loopScriptKeys,
                    circuitPayload,
                    Long.toString(loop.window().toMillis()),
                    Integer.toString(loop.threshold()),
                    Long.toString(loop.cooldown().toMillis()));
            if (rawLoop == null || rawLoop.isEmpty()) {
                return handleRedisFailure(caller, tool, new IllegalStateException("Empty Lua loop response"));
            }
            String loopCode = String.valueOf(rawLoop.getFirst());
            if ("LOOP".equals(loopCode)) {
                if (rawLoop.size() >= 3 && "TRIPPED".equals(String.valueOf(rawLoop.get(2)))) {
                    indexOpenCircuitQuietly(effectiveTenant, id);
                }
                return new BudgetDecision.LoopDetected(tool, parseLong(rawLoop, 1));
            }
            if (!"OK".equals(loopCode)) {
                return handleRedisFailure(caller, tool,
                        new IllegalStateException("Unexpected Lua loop response: " + loopCode));
            }

            if (properties.keySharding() == KeySharding.TENANT) {
                ScopeOutcome outcome = checkScopes(
                        caller, tool, scopes, windowMsStr, windowModeArg, declaredTokensStr);
                return outcome.finalDecision() != null ? outcome.finalDecision() : BudgetDecision.Allowed.INSTANCE;
            }
            List<ConsumedScope> consumed = new ArrayList<>(scopes.size());
            for (ScopeCheck scope : scopes) {
                ScopeOutcome outcome = checkScopes(
                        caller, tool, List.of(scope), windowMsStr, windowModeArg, declaredTokensStr);
                if (outcome.finalDecision() != null) {
                    rollbackConsumed(consumed, declaredTokens);
                    return outcome.finalDecision();
                }
                consumed.add(new ConsumedScope(scope, outcome.buckets().getFirst()));
            }
            return BudgetDecision.Allowed.INSTANCE;
        }
        catch (DataAccessException | RedisException e) {
            observation.error(e);
            return handleRedisFailure(caller, tool, e);
        }
    }

    /**
     * Runs one atomic Lua call that checks every given scope and consumes all of them only when
     * none rejects. All keys must hash to one Redis Cluster slot.
     */
    private ScopeOutcome checkScopes(
            CallerContext caller,
            String tool,
            List<ScopeCheck> scopes,
            String windowMsStr,
            String windowModeArg,
            String declaredTokensStr) {
        List<String> keys = new ArrayList<>(scopes.size() * 3);
        List<String> args = new ArrayList<>(3 + scopes.size() * 4);
        args.add(windowMsStr);
        args.add(windowModeArg);
        args.add(declaredTokensStr);
        for (ScopeCheck scope : scopes) {
            keys.addAll(scope.keys());
            args.add(scope.name());
            args.add(Long.toString(scope.limits().calls()));
            args.add(Long.toString(scope.limits().tokens()));
            args.add(Long.toString(scope.limits().duration().toMillis()));
        }
        List<?> raw = redis.execute(CHECK_AND_CONSUME_SCOPES_SCRIPT, keys, args.toArray());
        if (raw == null || raw.isEmpty()) {
            return ScopeOutcome.rejected(handleRedisFailure(
                    caller, tool, new IllegalStateException("Empty Lua budget response")));
        }
        String code = String.valueOf(raw.getFirst());
        if ("BUDGET".equals(code)) {
            return ScopeOutcome.rejected(new BudgetDecision.BudgetExceeded(
                    String.valueOf(raw.get(1)),
                    String.valueOf(raw.get(2)),
                    parseLong(raw, 3),
                    parseLong(raw, 4)));
        }
        if (!"OK".equals(code) || raw.size() != scopes.size() + 1) {
            return ScopeOutcome.rejected(handleRedisFailure(
                    caller, tool, new IllegalStateException("Unexpected Lua budget response: " + code)));
        }
        List<String> buckets = new ArrayList<>(scopes.size());
        for (int i = 1; i < raw.size(); i++) {
            buckets.add(String.valueOf(raw.get(i)));
        }
        return new ScopeOutcome(null, buckets);
    }

    private void indexOpenCircuitQuietly(String effectiveTenant, String circuitId) {
        try {
            redis.opsForSet().add(circuitsSetKey(effectiveTenant), circuitId);
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Failed to index open circuit {} in {}: {}",
                    circuitId, circuitsSetKey(effectiveTenant), e.getClass().getSimpleName());
        }
    }

    private void rollbackConsumed(List<ConsumedScope> consumed, long declaredTokens) {
        if (consumed.isEmpty()) {
            return;
        }
        String declaredTokensStr = Long.toString(declaredTokens);
        for (ConsumedScope entry : consumed) {
            try {
                redis.execute(
                        ROLLBACK_SCOPE_SCRIPT,
                        List.of(entry.scope().keys().get(0), entry.scope().keys().get(1)),
                        entry.bucket(),
                        declaredTokensStr);
            }
            catch (DataAccessException | RedisException e) {
                log.debug("Failed to roll back budget scope {}: {}", entry.scope().name(), e.getClass().getSimpleName());
            }
        }
    }

    private static List<ScopeCheck> buildScopeChecks(
            KeySharding sharding,
            String effectiveTenant,
            CallerContext caller,
            BudgetProperties.Limits limits) {
        List<ScopeCheck> scopes = new ArrayList<>(3);
        scopes.add(new ScopeCheck(
                "session",
                scopeKeys(sharding, effectiveTenant, "session", scopeIdHash(caller.sessionId())),
                limits.session()));
        scopes.add(new ScopeCheck(
                "agent",
                scopeKeys(sharding, effectiveTenant, "agent", scopeIdHash(caller.agentId())),
                limits.agent()));
        if (caller.onBehalfOf() != null) {
            scopes.add(new ScopeCheck(
                    "user",
                    scopeKeys(sharding, effectiveTenant, "user", scopeIdHash(caller.onBehalfOf())),
                    limits.user()));
        }
        return scopes;
    }

    private static String budgetDecisionTag(BudgetDecision decision) {
        return switch (decision) {
            case BudgetDecision.Allowed ignored -> VetogateObservations.DECISION_ALLOW;
            case BudgetDecision.BudgetExceeded ignored -> "BUDGET_EXCEEDED";
            case BudgetDecision.LoopDetected ignored -> "LOOP_DETECTED";
            case BudgetDecision.Unavailable ignored -> "UNAVAILABLE";
            case BudgetDecision.InvalidTokenDeclaration ignored -> "INVALID_TOKEN_DECLARATION";
        };
    }

    /**
     * Adds elapsed upstream duration (ms) to active scopes' {@code duration} counters.
     * Redis failures do not break the call; only a {@code WARN} log entry is emitted.
     */
    public void recordDuration(CallerContext caller, long durationMs) {
        if (!properties.enabled() || durationMs <= 0 || caller == null) {
            return;
        }
        String effectiveTenant = effectiveTenant(caller.tenantId());
        String windowMsStr = Long.toString(properties.window().toMillis());
        String durationMsStr = Long.toString(durationMs);
        KeySharding sharding = properties.keySharding();
        List<String> durationKeys = new ArrayList<>(3);
        durationKeys.add(scopeDurationKey(sharding, effectiveTenant, "session", scopeIdHash(caller.sessionId())));
        durationKeys.add(scopeDurationKey(sharding, effectiveTenant, "agent", scopeIdHash(caller.agentId())));
        if (caller.onBehalfOf() != null) {
            durationKeys.add(scopeDurationKey(sharding, effectiveTenant, "user", scopeIdHash(caller.onBehalfOf())));
        }
        try {
            if (sharding == KeySharding.TENANT) {
                redis.execute(RECORD_DURATION_SCOPE_SCRIPT, durationKeys, windowMsStr, durationMsStr);
            }
            else {
                for (String durationKey : durationKeys) {
                    redis.execute(RECORD_DURATION_SCOPE_SCRIPT, List.of(durationKey), windowMsStr, durationMsStr);
                }
            }
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Failed to record upstream duration in Redis: agent={} session={} duration_ms={} correlation={} error={}",
                    caller.agentId(), caller.sessionId(), durationMs, caller.correlationId(), e.getClass().getSimpleName());
        }
    }

    /** Lists open circuits and removes expired entries from the {@code vg:circuits} set. */
    public List<OpenCircuit> listOpenCircuits() {
        return listOpenCircuits(null);
    }

    /** Lists open circuits for the given tenant (or globally when tenancy is disabled) and removes expired entries. */
    public List<OpenCircuit> listOpenCircuits(String tenantId) {
        if (!properties.enabled()) {
            return List.of();
        }
        String effectiveTenant = effectiveTenant(tenantId);
        String circuitsSetKey = circuitsSetKey(effectiveTenant);
        try {
            Set<String> ids = redis.opsForSet().members(circuitsSetKey);
            if (ids == null || ids.isEmpty()) {
                return List.of();
            }
            List<OpenCircuit> open = new ArrayList<>();
            for (String id : ids) {
                String key = circuitKey(effectiveTenant, id);
                String raw = redis.opsForValue().get(key);
                Long pttlMs = raw == null ? null : redis.getExpire(key, TimeUnit.MILLISECONDS);
                if (raw == null || pttlMs == null || pttlMs == -2L) {
                    redis.opsForSet().remove(circuitsSetKey, id);
                    continue;
                }
                long retryAfterSeconds = pttlMs > 0 ? (pttlMs + 999L) / 1000L : 1L;
                try {
                    CircuitPayload payload = jsonMapper.readValue(raw, CircuitPayload.class);
                    open.add(new OpenCircuit(
                            id,
                            payload.agentId(),
                            payload.onBehalfOf(),
                            payload.tool(),
                            payload.openedAt(),
                            retryAfterSeconds));
                }
                catch (JacksonException e) {
                    log.warn("Skipped malformed circuit entry: id={}", id);
                }
            }
            open.sort(Comparator.comparing(OpenCircuit::openedAt, Comparator.nullsLast(Comparator.reverseOrder())));
            return open;
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Failed to read open circuits (Redis unreachable): {}", e.getClass().getSimpleName());
            throw new BudgetUnavailableException("Budget service (Redis) is unavailable", e);
        }
    }

    /**
     * Closes an open circuit, removes it from the {@code vg:circuits} set, and clears related
     * loop counters via {@code SCAN}.
     */
    public void resetCircuit(String id, String actor) {
        resetCircuit(id, actor, null);
    }

    /**
     * Closes an open circuit for the given tenant (or globally when tenancy is disabled) and clears
     * its associated loop counters.
     */
    public void resetCircuit(String id, String actor, String tenantId) {
        if (id == null || !CIRCUIT_ID_PATTERN.matcher(id).matches()) {
            throw new InvalidCircuitIdException("Circuit ID must be 32 lowercase hex characters");
        }
        if (!properties.enabled()) {
            throw new CircuitNotFoundException(id);
        }
        String effectiveTenant = effectiveTenant(tenantId);
        try {
            Boolean deleted = redis.delete(circuitKey(effectiveTenant, id));
            redis.opsForSet().remove(circuitsSetKey(effectiveTenant), id);
            if (!Boolean.TRUE.equals(deleted)) {
                throw new CircuitNotFoundException(id);
            }
            deleteByScan(loopScanPattern(effectiveTenant, id));
            log.info("Circuit manually reset: id={} actor={} tenant={}", id, actor, effectiveTenant);
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Failed to reset circuit (Redis unreachable): id={} actor={} error={}",
                    id, actor, e.getClass().getSimpleName());
            throw new BudgetUnavailableException("Budget service (Redis) is unavailable", e);
        }
    }

    private String effectiveTenant(String tenantId) {
        return tenantLimits.enabled() ? tenantId : null;
    }

    static String keyPrefix(String tenantId) {
        return (tenantId == null || tenantId.isEmpty()) ? "vg:" : "vg:t:" + tenantId + ":";
    }

    static String circuitsSetKey(String tenantId) {
        return keyPrefix(tenantId) + "circuits";
    }

    static String circuitTag(String tenantId, String circuitId) {
        return (tenantId == null || tenantId.isEmpty())
                ? "c:" + circuitId
                : "t:" + tenantId + ":c:" + circuitId;
    }

    static String circuitKey(String tenantId, String circuitId) {
        return "vg:{" + circuitTag(tenantId, circuitId) + "}:circuit";
    }

    static String loopKey(String tenantId, String circuitId, String argsHash) {
        return "vg:{" + circuitTag(tenantId, circuitId) + "}:loop:" + argsHash;
    }

    static String loopScanPattern(String tenantId, String circuitId) {
        return "vg:{" + circuitTag(tenantId, circuitId) + "}:loop:*";
    }

    static List<String> loopKeys(String tenantId, String circuitId, String argsHash) {
        return List.of(circuitKey(tenantId, circuitId), loopKey(tenantId, circuitId, argsHash));
    }

    static String scopeTag(String tenantId, String scopeName, String scopeHash) {
        return (tenantId == null || tenantId.isEmpty())
                ? scopeName + ":" + scopeHash
                : "t:" + tenantId + ":" + scopeName + ":" + scopeHash;
    }

    static String tenantBudgetTag(String tenantId) {
        return (tenantId == null || tenantId.isEmpty()) ? "b" : "t:" + tenantId + ":b";
    }

    /** Common prefix of one scope's counter keys, ending with {@code ':'}. */
    static String scopeKeyBase(KeySharding sharding, String tenantId, String scopeName, String scopeHash) {
        return sharding == KeySharding.TENANT
                ? "vg:{" + tenantBudgetTag(tenantId) + "}:" + scopeName + ":" + scopeHash + ":"
                : "vg:{" + scopeTag(tenantId, scopeName, scopeHash) + "}:";
    }

    static List<String> scopeKeys(KeySharding sharding, String tenantId, String scopeName, String scopeHash) {
        String base = scopeKeyBase(sharding, tenantId, scopeName, scopeHash);
        return List.of(base + "calls", base + "tokens", base + "duration");
    }

    static String scopeDurationKey(KeySharding sharding, String tenantId, String scopeName, String scopeHash) {
        return scopeKeyBase(sharding, tenantId, scopeName, scopeHash) + "duration";
    }

    /** Computes the 32-hex-character circuit ID from the {@code (agentId, onBehalfOf, tool)} triple. */
    public static String circuitId(String agentId, String onBehalfOf, String tool) {
        String raw = agentId + "\u0000" + (onBehalfOf == null ? "" : onBehalfOf) + "\u0000" + tool;
        return CanonicalHash.sha256Prefix(raw, HASH_PREFIX_LENGTH);
    }

    /** Hashes a scope ID to 32 hex characters to prevent Redis key injection. */
    public static String scopeIdHash(String scopeId) {
        return CanonicalHash.sha256Prefix(scopeId, HASH_PREFIX_LENGTH);
    }

    /** Returns the canonical JSON SHA-256 digest of tool arguments. */
    public static String argsHash(Map<String, Object> arguments) {
        return CanonicalHash.sha256Json(arguments == null ? Map.of() : arguments);
    }

    /**
     * Parses the {@value #TOKEN_META_KEY} value from {@code meta}.
     * Returns {@code 0} if absent, or {@code -1} if invalid.
     */
    static long parseDeclaredTokens(Map<String, Object> meta) {
        if (meta == null || !meta.containsKey(TOKEN_META_KEY)) {
            return 0L;
        }
        Object raw = meta.get(TOKEN_META_KEY);
        if (raw == null) {
            return 0L;
        }
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte) {
            long value = ((Number) raw).longValue();
            return value >= 0 ? value : -1L;
        }
        if (raw instanceof BigInteger bi) {
            if (bi.signum() < 0 || bi.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
                return -1L;
            }
            return bi.longValueExact();
        }
        if (raw instanceof Double d) {
            if (!Double.isFinite(d) || d < 0) {
                return -1L;
            }
            return parseWholeDecimal(BigDecimal.valueOf(d));
        }
        if (raw instanceof Float f) {
            if (!Float.isFinite(f) || f < 0) {
                return -1L;
            }
            return parseWholeDecimal(BigDecimal.valueOf(f));
        }
        if (raw instanceof BigDecimal bd) {
            return parseWholeDecimal(bd);
        }
        if (raw instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.isEmpty() || !NON_NEGATIVE_INT.matcher(trimmed).matches()) {
                return -1L;
            }
            try {
                return Long.parseLong(trimmed);
            }
            catch (NumberFormatException e) {
                return -1L;
            }
        }
        return -1L;
    }

    private static long parseWholeDecimal(BigDecimal decimal) {
        if (decimal.signum() < 0) {
            return -1L;
        }
        BigDecimal normalized = decimal.stripTrailingZeros();
        if (normalized.scale() > 0) {
            return -1L;
        }
        try {
            return normalized.longValueExact();
        }
        catch (ArithmeticException e) {
            return -1L;
        }
    }

    private BudgetDecision handleRedisFailure(CallerContext caller, String tool, Exception error) {
        if (properties.onRedisFailure() == RedisFailureMode.ALLOW) {
            log.warn("Budget service (Redis) unreachable; allowing call because on-redis-failure=allow: "
                    + "tool={} agent={} on_behalf_of={} session={} correlation={} error={}",
                    tool, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                    caller.correlationId(), error.getClass().getSimpleName());
            return BudgetDecision.Allowed.REDIS_FAILURE_ALLOWED;
        }
        log.warn("Budget service (Redis) unreachable; fail-closed deny: "
                + "tool={} agent={} on_behalf_of={} session={} correlation={} error={}",
                tool, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                caller.correlationId(), error.getClass().getSimpleName());
        return BudgetDecision.Unavailable.INSTANCE;
    }

    private void deleteByScan(String pattern) {
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(SCAN_BATCH_SIZE)
                .build();
        List<String> keysToDelete = new ArrayList<>();
        Cursor<String> cursor = redis.scan(options);
        try {
            while (cursor.hasNext()) {
                keysToDelete.add(cursor.next());
            }
        }
        finally {
            closeQuietly(cursor);
        }
        for (int i = 0; i < keysToDelete.size(); i += SCAN_BATCH_SIZE) {
            int end = Math.min(i + SCAN_BATCH_SIZE, keysToDelete.size());
            redis.delete(keysToDelete.subList(i, end));
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        }
        catch (Exception e) {
            log.debug("Failed to close Redis scan cursor", e);
        }
    }

    private static long parseLong(List<?> values, int index) {
        return Long.parseLong(String.valueOf(values.get(index)));
    }

    private static <T> DefaultRedisScript<T> script(String source, Class<T> resultType) {
        DefaultRedisScript<T> script = new DefaultRedisScript<>();
        script.setScriptText(source);
        script.setResultType(resultType);
        return script;
    }

    /** Circuit metadata stored under the {@code vg:{c:<id>}:circuit} key. */
    private record CircuitPayload(String agentId, String onBehalfOf, String tool, Instant openedAt) {
    }

    private record ScopeCheck(String name, List<String> keys, BudgetProperties.ScopeLimits limits) {
    }

    private record ConsumedScope(ScopeCheck scope, String bucket) {
    }

    /**
     * Result of one scope script call: {@code finalDecision} is set when the call must not proceed
     * (budget exceeded, or the Redis failure decision); otherwise {@code buckets} holds the
     * consumed call bucket of each scope, in order.
     */
    private record ScopeOutcome(BudgetDecision finalDecision, List<String> buckets) {

        static ScopeOutcome rejected(BudgetDecision decision) {
            return new ScopeOutcome(decision, List.of());
        }
    }
}
