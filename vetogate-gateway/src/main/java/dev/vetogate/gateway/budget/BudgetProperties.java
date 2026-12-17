package dev.vetogate.gateway.budget;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Bütçe, hız sınırı ve döngü kesici ayarları ({@code vetogate.budget}).
 *
 * @param enabled        {@code false} ise bütçe ve döngü kesici tamamen kapalıdır; Redis'e gidilmez
 * @param onRedisFailure Redis erişilemez olduğunda fail-closed ({@code deny}) ya da fail-open ({@code allow})
 * @param window         sabit bütçe penceresi süresi
 * @param limits         oturum, ajan ve kullanıcı kapsamları için metrik sınırları
 * @param loop           döngü tespiti ve devre kesici ayarları
 */
@ConfigurationProperties("vetogate.budget")
public record BudgetProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("deny") RedisFailureMode onRedisFailure,
        @DefaultValue("1h") Duration window,
        @DefaultValue Limits limits,
        @DefaultValue Loop loop) {

    public BudgetProperties {
        onRedisFailure = onRedisFailure == null ? RedisFailureMode.DENY : onRedisFailure;
        window = window == null ? Duration.ofHours(1) : window;
        limits = limits == null ? Limits.defaults() : limits;
        loop = loop == null ? Loop.defaults() : loop;

        if (window.isZero() || window.isNegative() || window.toMillis() <= 0) {
            throw new IllegalArgumentException("vetogate.budget.window en az 1ms olmalı");
        }
    }

    /**
     * Kapsam bazlı limitler.
     *
     * @param session oturum kapsamı sınırları
     * @param agent   ajan kapsamı sınırları
     * @param user    kullanıcı ({@code on_behalf_of}) kapsamı sınırları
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
     * Tek bir kapsam için limit değerleri. Herhangi bir metrik 0 ise o metrik sınırsızdır.
     *
     * @param calls    pencere başına en fazla çağrı sayısı (0 = sınırsız)
     * @param duration pencere başına en fazla toplam upstream süresi (0 = sınırsız)
     * @param tokens   pencere başına en fazla beyan edilen token sayısı (0 = sınırsız)
     */
    public record ScopeLimits(
            @DefaultValue("0") long calls,
            @DefaultValue("0s") Duration duration,
            @DefaultValue("0") long tokens) {

        public static final ScopeLimits UNLIMITED = new ScopeLimits(0, Duration.ZERO, 0);

        public ScopeLimits {
            duration = duration == null ? Duration.ZERO : duration;
            if (calls < 0) {
                throw new IllegalArgumentException("vetogate.budget.limits çağrı limiti negatif olamaz");
            }
            if (duration.isNegative()) {
                throw new IllegalArgumentException("vetogate.budget.limits süre limiti negatif olamaz");
            }
            if (!duration.isZero() && duration.toMillis() <= 0) {
                throw new IllegalArgumentException("vetogate.budget.limits süre limiti 0 ya da en az 1ms olmalı");
            }
            if (tokens < 0) {
                throw new IllegalArgumentException("vetogate.budget.limits token limiti negatif olamaz");
            }
        }
    }

    /**
     * Döngü kesici ayarları.
     *
     * @param window    tekrarların sayıldığı pencere
     * @param threshold aynı (ajan, kullanıcı, araç, parametre özeti) kaçıncı kez görülünce devre açılır (en az 2)
     * @param cooldown  açık devrenin soğuma süresi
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
                throw new IllegalArgumentException("vetogate.budget.loop.window en az 1ms olmalı");
            }
            if (threshold < 2) {
                throw new IllegalArgumentException("vetogate.budget.loop.threshold en az 2 olmalı");
            }
            if (cooldown.isZero() || cooldown.isNegative() || cooldown.toMillis() <= 0) {
                throw new IllegalArgumentException("vetogate.budget.loop.cooldown en az 1ms olmalı");
            }
        }
    }
}
