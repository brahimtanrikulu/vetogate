package dev.vetogate.gateway.budget;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Budget, rate limit, and loop breaker settings ({@code vetogate.budget}).
 *
 * @param enabled        if {@code false}, budget and loop breaker are completely disabled and Redis is not called
 * @param onRedisFailure fail-closed ({@code deny}) or fail-open ({@code allow}) when Redis is unreachable
 * @param window         budget window duration
 * @param windowMode     call-limit window algorithm ({@code fixed} or {@code sliding}); token and duration limits
 *                       always use fixed windows
 * @param keySharding    how budget counters spread over Redis Cluster hash slots ({@code tenant}: one slot per
 *                       tenant and atomic checks across scopes; {@code scope}: one slot per scope)
 * @param limits         metric limits for session, agent, and user scopes
 * @param loop           loop detection and circuit breaker settings
 */
@ConfigurationProperties("vetogate.budget")
public record BudgetProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("deny") RedisFailureMode onRedisFailure,
        @DefaultValue("1h") Duration window,
        @DefaultValue("fixed") WindowMode windowMode,
        @DefaultValue("tenant") KeySharding keySharding,
        @DefaultValue Limits limits,
        @DefaultValue Loop loop) {

    @ConstructorBinding
    public BudgetProperties {
        onRedisFailure = onRedisFailure == null ? RedisFailureMode.DENY : onRedisFailure;
        window = window == null ? Duration.ofHours(1) : window;
        windowMode = windowMode == null ? WindowMode.FIXED : windowMode;
        keySharding = keySharding == null ? KeySharding.TENANT : keySharding;
        limits = limits == null ? Limits.defaults() : limits;
        loop = loop == null ? Loop.defaults() : loop;

        if (window.isZero() || window.isNegative() || window.toMillis() <= 0) {
            throw new IllegalArgumentException("vetogate.budget.window must be at least 1ms");
        }
    }

    /** Convenience constructor using the default {@link WindowMode#FIXED}. */
    public BudgetProperties(
            boolean enabled,
            RedisFailureMode onRedisFailure,
            Duration window,
            Limits limits,
            Loop loop) {
        this(enabled, onRedisFailure, window, WindowMode.FIXED, limits, loop);
    }

    /** Convenience constructor using the default {@link KeySharding#TENANT}. */
    public BudgetProperties(
            boolean enabled,
            RedisFailureMode onRedisFailure,
            Duration window,
            WindowMode windowMode,
            Limits limits,
            Loop loop) {
        this(enabled, onRedisFailure, window, windowMode, KeySharding.TENANT, limits, loop);
    }

    /**
     * Per-scope limits.
     *
     * @param session session scope limits
     * @param agent   agent scope limits
     * @param user    user ({@code on_behalf_of}) scope limits
     */
    public record Limits(
            @DefaultValue ScopeLimits session,
            @DefaultValue ScopeLimits agent,
            @DefaultValue ScopeLimits user) {

        public static Limits defaults() {
            return new Limits(
                    new ScopeLimits(100, Duration.ZERO, 0),
                    new ScopeLimits(1000, Duration.ZERO, 0),
                    new ScopeLimits(500, Duration.ZERO, 0));
        }

        public Limits {
            session = session == null ? ScopeLimits.UNLIMITED : session;
            agent = agent == null ? ScopeLimits.UNLIMITED : agent;
            user = user == null ? ScopeLimits.UNLIMITED : user;
        }
    }

    /**
     * Limit values for a single scope. A metric set to 0 is unlimited.
     *
     * @param calls    maximum number of calls per window (0 = unlimited)
     * @param duration maximum cumulative upstream duration per window (0 = unlimited)
     * @param tokens   maximum declared tokens per window (0 = unlimited)
     */
    public record ScopeLimits(
            @DefaultValue("0") long calls,
            @DefaultValue("0s") Duration duration,
            @DefaultValue("0") long tokens) {

        public static final ScopeLimits UNLIMITED = new ScopeLimits(0, Duration.ZERO, 0);

        public ScopeLimits {
            duration = duration == null ? Duration.ZERO : duration;
            if (calls < 0) {
                throw new IllegalArgumentException("vetogate.budget.limits call limit cannot be negative");
            }
            if (duration.isNegative()) {
                throw new IllegalArgumentException("vetogate.budget.limits duration limit cannot be negative");
            }
            if (!duration.isZero() && duration.toMillis() <= 0) {
                throw new IllegalArgumentException("vetogate.budget.limits duration limit must be 0 or at least 1ms");
            }
            if (tokens < 0) {
                throw new IllegalArgumentException("vetogate.budget.limits token limit cannot be negative");
            }
        }
    }

    /**
     * Loop breaker settings.
     *
     * @param window    window in which repeated calls are counted
     * @param threshold repetition count of the same (agent, user, tool, argument digest) that opens the circuit (at least 2)
     * @param cooldown  cooldown duration of an open circuit
     */
    public record Loop(
            @DefaultValue("60s") Duration window,
            @DefaultValue("5") int threshold,
            @DefaultValue("5m") Duration cooldown) {

        public static Loop defaults() {
            return new Loop(Duration.ofSeconds(60), 5, Duration.ofMinutes(5));
        }

        public Loop {
            window = window == null ? Duration.ofSeconds(60) : window;
            cooldown = cooldown == null ? Duration.ofMinutes(5) : cooldown;
            if (window.isZero() || window.isNegative() || window.toMillis() <= 0) {
                throw new IllegalArgumentException("vetogate.budget.loop.window must be at least 1ms");
            }
            if (threshold < 2) {
                throw new IllegalArgumentException("vetogate.budget.loop.threshold must be at least 2");
            }
            if (cooldown.isZero() || cooldown.isNegative() || cooldown.toMillis() <= 0) {
                throw new IllegalArgumentException("vetogate.budget.loop.cooldown must be at least 1ms");
            }
        }
    }
}
