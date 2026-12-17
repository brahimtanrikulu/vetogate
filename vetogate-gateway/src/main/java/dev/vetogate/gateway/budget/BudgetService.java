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
import dev.vetogate.gateway.security.CallerContext;
import io.lettuce.core.RedisException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis tabanlı bütçe (çağrı, token, süre) ve döngü kesici servisi.
 * <p>
 * Her araç çağrısında devre durumu, döngü sayacı ve üç kapsamlı (oturum, ajan, kullanıcı)
 * bütçe kontrolü tek bir atomik Lua betiği ile tek ağ turunda çalıştırılır. Zaman penceresi
 * gateway örnekleri arasında saat kaymasını önlemek için Redis {@code TIME} komutundan
 * hesaplanır.
 * <p>
 * <b>Redis Cluster notu:</b> Çok anahtarlı Lua betikleri tek düğümlü Redis ya da Redis
 * Sentinel kurulumunu varsayar; anahtarlar farklı hash slot'larına düşeceği için Redis
 * Cluster desteklenmez.
 */
@Service
public class BudgetService {

    public static final String TOKEN_META_KEY = "vetogate/tokens";

    static final String CIRCUIT_KEY_PREFIX = "vg:c:";

    static final String CIRCUITS_SET_KEY = "vg:circuits";

    static final String LOOP_KEY_PREFIX = "vg:l:";

    private static final int HASH_PREFIX_LENGTH = 32;

    private static final Pattern CIRCUIT_ID_PATTERN = Pattern.compile("[0-9a-f]{32}");

    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("[0-9]+");

    private static final int SCAN_BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(BudgetService.class);

    // Tek turda: 1) açık devre kontrolü, 2) döngü sayacı + devre açma, 3) bütçe kontrolü ve tüketimi.
    private static final String CHECK_AND_CONSUME_LUA = """
            if redis.call('EXISTS', KEYS[1]) == 1 then
                local pttl = redis.call('PTTL', KEYS[1])
                local retry = pttl > 0 and math.ceil(pttl / 1000) or 1
                return {'LOOP', string.format('%.0f', retry)}
            end

            local loopWindowMs = tonumber(ARGV[3])
            local loopThreshold = tonumber(ARGV[4])
            local loopCooldownMs = tonumber(ARGV[5])

            local loopCount = redis.call('INCR', KEYS[3])
            if loopCount == 1 then
                redis.call('PEXPIRE', KEYS[3], loopWindowMs)
            end
            if loopCount >= loopThreshold then
                redis.call('SET', KEYS[1], ARGV[2], 'PX', loopCooldownMs)
                redis.call('SADD', KEYS[2], ARGV[1])
                return {'LOOP', string.format('%.0f', math.ceil(loopCooldownMs / 1000))}
            end

            local budgetWindowMs = tonumber(ARGV[6])
            local declaredTokens = tonumber(ARGV[7])

            local now = redis.call('TIME')
            local nowMs = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            local bucket = math.floor(nowMs / budgetWindowMs)
            local bucketStr = string.format('%.0f', bucket)
            local windowEndMs = (bucket + 1) * budgetWindowMs
            local remainingMs = windowEndMs - nowMs
            if remainingMs < 1 then
                remainingMs = 1
            end
            local retryAfterStr = string.format('%.0f', math.ceil(remainingMs / 1000))
            local expireAtStr = string.format('%.0f', windowEndMs + 5000)

            local scopes = {
                { 'session', ARGV[8],  tonumber(ARGV[9]),  tonumber(ARGV[10]), tonumber(ARGV[11]) },
                { 'agent',   ARGV[12], tonumber(ARGV[13]), tonumber(ARGV[14]), tonumber(ARGV[15]) }
            }
            if ARGV[16] ~= '' then
                scopes[3] = { 'user', ARGV[16], tonumber(ARGV[17]), tonumber(ARGV[18]), tonumber(ARGV[19]) }
            end

            for i = 1, #scopes do
                local scopeName = scopes[i][1]
                local scopeHash = scopes[i][2]
                local callsLimit = scopes[i][3]
                local tokensLimit = scopes[i][4]
                local durationLimit = scopes[i][5]
                local prefix = 'vg:b:' .. scopeName .. ':' .. scopeHash .. ':' .. bucketStr .. ':'

                if callsLimit > 0 then
                    local currentCalls = tonumber(redis.call('GET', prefix .. 'calls') or '0')
                    if currentCalls + 1 > callsLimit then
                        return {'BUDGET', scopeName, 'calls', string.format('%.0f', callsLimit), retryAfterStr}
                    end
                end
                if tokensLimit > 0 then
                    local currentTokens = tonumber(redis.call('GET', prefix .. 'tokens') or '0')
                    if currentTokens + declaredTokens > tokensLimit then
                        return {'BUDGET', scopeName, 'tokens', string.format('%.0f', tokensLimit), retryAfterStr}
                    end
                end
                if durationLimit > 0 then
                    local currentDuration = tonumber(redis.call('GET', prefix .. 'duration') or '0')
                    if currentDuration >= durationLimit then
                        return {'BUDGET', scopeName, 'duration', string.format('%.0f', durationLimit), retryAfterStr}
                    end
                end
            end

            for i = 1, #scopes do
                local scopeName = scopes[i][1]
                local scopeHash = scopes[i][2]
                local prefix = 'vg:b:' .. scopeName .. ':' .. scopeHash .. ':' .. bucketStr .. ':'

                local callsKey = prefix .. 'calls'
                local newCalls = redis.call('INCR', callsKey)
                if newCalls == 1 then
                    redis.call('PEXPIREAT', callsKey, expireAtStr)
                end

                if declaredTokens > 0 then
                    local tokensKey = prefix .. 'tokens'
                    local newTokens = redis.call('INCRBY', tokensKey, declaredTokens)
                    if newTokens == declaredTokens then
                        redis.call('PEXPIREAT', tokensKey, expireAtStr)
                    end
                end
            end

            return {'OK', bucketStr}
            """;

    // Upstream çağrısı sonrası geçen süreyi (ms) her aktif kapsamın süre sayacına ekler.
    private static final String RECORD_DURATION_LUA = """
            local budgetWindowMs = tonumber(ARGV[1])
            local durationMs = tonumber(ARGV[2])

            local now = redis.call('TIME')
            local nowMs = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            local bucket = math.floor(nowMs / budgetWindowMs)
            local bucketStr = string.format('%.0f', bucket)
            local expireAtStr = string.format('%.0f', (bucket + 1) * budgetWindowMs + 5000)

            local scopes = {
                { 'session', ARGV[3] },
                { 'agent',   ARGV[4] }
            }
            if ARGV[5] ~= '' then
                scopes[3] = { 'user', ARGV[5] }
            end

            for i = 1, #scopes do
                local key = 'vg:b:' .. scopes[i][1] .. ':' .. scopes[i][2] .. ':' .. bucketStr .. ':duration'
                local newVal = redis.call('INCRBY', key, durationMs)
                if newVal == durationMs then
                    redis.call('PEXPIREAT', key, expireAtStr)
                end
            end

            return 1
            """;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CHECK_AND_CONSUME_SCRIPT = script(CHECK_AND_CONSUME_LUA, List.class);

    private static final DefaultRedisScript<Long> RECORD_DURATION_SCRIPT = script(RECORD_DURATION_LUA, Long.class);

    private final BudgetProperties properties;

    private final StringRedisTemplate redis;

    private final JsonMapper jsonMapper;

    private final Clock clock;

    public BudgetService(
            BudgetProperties properties,
            StringRedisTemplate redis,
            JsonMapper jsonMapper,
            Optional<Clock> clock) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.redis = Objects.requireNonNull(redis, "redis");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = clock.orElse(Clock.systemUTC());
    }

    /**
     * Devre, döngü ve bütçe kontrollerini atomik olarak çalıştırır.
     * <p>
     * {@code vetogate.budget.enabled=false} ise Redis'e hiç gidilmeden izin döner.
     * Geçersiz {@code vetogate/tokens} beyanı Redis'e gidilmeden reddedilir.
     */
    public BudgetDecision checkAndConsume(
            CallerContext caller,
            String tool,
            Map<String, Object> arguments,
            Map<String, Object> meta) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(tool, "tool");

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

        BudgetProperties.Limits limits = properties.limits();
        BudgetProperties.Loop loop = properties.loop();
        String userHash = caller.onBehalfOf() == null ? "" : scopeIdHash(caller.onBehalfOf());

        List<String> keys = List.of(
                CIRCUIT_KEY_PREFIX + id,
                CIRCUITS_SET_KEY,
                LOOP_KEY_PREFIX + id + ":" + argsHash);

        try {
            List<?> rawResult = redis.execute(
                    CHECK_AND_CONSUME_SCRIPT,
                    keys,
                    id,
                    circuitPayload,
                    Long.toString(loop.window().toMillis()),
                    Integer.toString(loop.threshold()),
                    Long.toString(loop.cooldown().toMillis()),
                    Long.toString(properties.window().toMillis()),
                    Long.toString(declaredTokens),
                    scopeIdHash(caller.sessionId()),
                    Long.toString(limits.session().calls()),
                    Long.toString(limits.session().tokens()),
                    Long.toString(limits.session().duration().toMillis()),
                    scopeIdHash(caller.agentId()),
                    Long.toString(limits.agent().calls()),
                    Long.toString(limits.agent().tokens()),
                    Long.toString(limits.agent().duration().toMillis()),
                    userHash,
                    Long.toString(limits.user().calls()),
                    Long.toString(limits.user().tokens()),
                    Long.toString(limits.user().duration().toMillis()));
            return interpretResult(rawResult, tool, caller);
        }
        catch (DataAccessException | RedisException e) {
            return handleRedisFailure(caller, tool, e);
        }
    }

    /**
     * Upstream çağrısında harcanan süreyi (ms) aktif kapsamların {@code duration} sayacına ekler.
     * Redis hatası çağrıyı bozmaz; yalnız {@code WARN} logu yazılır.
     */
    public void recordDuration(CallerContext caller, long durationMs) {
        if (!properties.enabled() || durationMs <= 0 || caller == null) {
            return;
        }
        String userHash = caller.onBehalfOf() == null ? "" : scopeIdHash(caller.onBehalfOf());
        try {
            redis.execute(
                    RECORD_DURATION_SCRIPT,
                    List.of(),
                    Long.toString(properties.window().toMillis()),
                    Long.toString(durationMs),
                    scopeIdHash(caller.sessionId()),
                    scopeIdHash(caller.agentId()),
                    userHash);
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Upstream süresi Redis'e yazılamadı: agent={} session={} duration_ms={} correlation={} hata={}",
                    caller.agentId(), caller.sessionId(), durationMs, caller.correlationId(), e.getClass().getSimpleName());
        }
    }

    /** Açık devreleri listeler ve süresi dolmuş üyeleri {@code vg:circuits} kümesinden temizler. */
    public List<OpenCircuit> listOpenCircuits() {
        if (!properties.enabled()) {
            return List.of();
        }
        try {
            Set<String> ids = redis.opsForSet().members(CIRCUITS_SET_KEY);
            if (ids == null || ids.isEmpty()) {
                return List.of();
            }
            List<OpenCircuit> open = new ArrayList<>();
            for (String id : ids) {
                String key = CIRCUIT_KEY_PREFIX + id;
                String raw = redis.opsForValue().get(key);
                Long pttlMs = raw == null ? null : redis.getExpire(key, TimeUnit.MILLISECONDS);
                if (raw == null || pttlMs == null || pttlMs == -2L) {
                    redis.opsForSet().remove(CIRCUITS_SET_KEY, id);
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
                    log.warn("Bozuk devre kaydı atlandı: id={}", id);
                }
            }
            open.sort(Comparator.comparing(OpenCircuit::openedAt, Comparator.nullsLast(Comparator.reverseOrder())));
            return open;
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Açık devreler okunamadı (Redis erişilemiyor): {}", e.getClass().getSimpleName());
            throw new BudgetUnavailableException("Bütçe servisine (Redis) ulaşılamıyor", e);
        }
    }

    /**
     * Açık devreyi kapatır, {@code vg:circuits} kümesinden çıkarır ve ilgili {@code vg:l:<id>:*}
     * döngü sayaçlarını {@code SCAN} ile temizler.
     */
    public void resetCircuit(String id, String actor) {
        if (id == null || !CIRCUIT_ID_PATTERN.matcher(id).matches()) {
            throw new InvalidCircuitIdException("Devre kimliği 32 küçük harf hex karakter olmalı");
        }
        if (!properties.enabled()) {
            throw new CircuitNotFoundException(id);
        }
        try {
            Boolean deleted = redis.delete(CIRCUIT_KEY_PREFIX + id);
            redis.opsForSet().remove(CIRCUITS_SET_KEY, id);
            if (!Boolean.TRUE.equals(deleted)) {
                throw new CircuitNotFoundException(id);
            }
            deleteByScan(LOOP_KEY_PREFIX + id + ":*");
            log.info("Devre elle sıfırlandı: id={} actor={}", id, actor);
        }
        catch (DataAccessException | RedisException e) {
            log.warn("Devre sıfırlanamadı (Redis erişilemiyor): id={} actor={} hata={}",
                    id, actor, e.getClass().getSimpleName());
            throw new BudgetUnavailableException("Bütçe servisine (Redis) ulaşılamıyor", e);
        }
    }

    /** {@code (agentId, onBehalfOf, tool)} üçlüsünden 32 hex karakterlik devre kimliğini üretir. */
    public static String circuitId(String agentId, String onBehalfOf, String tool) {
        String raw = agentId + "\u0000" + (onBehalfOf == null ? "" : onBehalfOf) + "\u0000" + tool;
        return CanonicalHash.sha256Prefix(raw, HASH_PREFIX_LENGTH);
    }

    /** Kapsam kimliğini Redis anahtar enjeksiyonuna karşı 32 hex karakter olarak özetler. */
    public static String scopeIdHash(String scopeId) {
        return CanonicalHash.sha256Prefix(scopeId, HASH_PREFIX_LENGTH);
    }

    /** Araç argümanlarının kanonik JSON SHA-256 özetini döner. */
    public static String argsHash(Map<String, Object> arguments) {
        return CanonicalHash.sha256Json(arguments == null ? Map.of() : arguments);
    }

    /**
     * {@code meta} içindeki {@value #TOKEN_META_KEY} değerini ayrıştırır.
     * Yoksa {@code 0}, geçersizse {@code -1} döner.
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

    private BudgetDecision interpretResult(List<?> rawResult, String tool, CallerContext caller) {
        if (rawResult == null || rawResult.isEmpty()) {
            return handleRedisFailure(caller, tool, new IllegalStateException("Boş Lua yanıtı"));
        }
        String code = String.valueOf(rawResult.getFirst());
        return switch (code) {
            case "OK" -> BudgetDecision.Allowed.INSTANCE;
            case "LOOP" -> new BudgetDecision.LoopDetected(tool, parseLong(rawResult, 1));
            case "BUDGET" -> new BudgetDecision.BudgetExceeded(
                    String.valueOf(rawResult.get(1)),
                    String.valueOf(rawResult.get(2)),
                    parseLong(rawResult, 3),
                    parseLong(rawResult, 4));
            default -> handleRedisFailure(caller, tool, new IllegalStateException("Beklenmeyen Lua yanıtı: " + code));
        };
    }

    private BudgetDecision handleRedisFailure(CallerContext caller, String tool, Exception error) {
        if (properties.onRedisFailure() == RedisFailureMode.ALLOW) {
            log.warn("Bütçe servisine (Redis) ulaşılamıyor; on-redis-failure=allow olduğu için çağrı geçiriliyor: "
                    + "tool={} agent={} on_behalf_of={} session={} correlation={} hata={}",
                    tool, caller.agentId(), caller.onBehalfOf(), caller.sessionId(),
                    caller.correlationId(), error.getClass().getSimpleName());
            return BudgetDecision.Allowed.REDIS_FAILURE_ALLOWED;
        }
        log.warn("Bütçe servisine (Redis) ulaşılamıyor; fail-closed ret: "
                + "tool={} agent={} on_behalf_of={} session={} correlation={} hata={}",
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
            log.debug("Redis tarama imleci kapatılamadı", e);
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

    /** {@code vg:c:<id>} anahtarında saklanan devre üstverisi. */
    private record CircuitPayload(String agentId, String onBehalfOf, String tool, Instant openedAt) {
    }
}
