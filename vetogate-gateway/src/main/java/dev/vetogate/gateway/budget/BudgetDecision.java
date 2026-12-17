package dev.vetogate.gateway.budget;

import java.util.Objects;

/** Bütçe ve döngü kesici kontrol sonucu. */
public sealed interface BudgetDecision {

    /** Çağrı bütçe ve döngü sınırları içinde; devam edebilir. */
    record Allowed(boolean redisFailureAllowed) implements BudgetDecision {

        public static final Allowed INSTANCE = new Allowed(false);

        /** Call was allowed through because Redis was unavailable with {@code on-redis-failure=allow}. */
        public static final Allowed REDIS_FAILURE_ALLOWED = new Allowed(true);
    }

    /**
     * Bir kapsamın çağrı, token ya da süre limiti aşıldı.
     *
     * @param scope             limitin aşıldığı kapsam ({@code session}, {@code agent}, {@code user})
     * @param metric            aşılan metrik ({@code calls}, {@code tokens}, {@code duration})
     * @param limit             yapılandırılmış sınır (süre için milisaniye)
     * @param retryAfterSeconds pencere bitimine kalan süre (saniye)
     */
    record BudgetExceeded(String scope, String metric, long limit, long retryAfterSeconds)
            implements BudgetDecision {

        public BudgetExceeded {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(metric, "metric");
        }
    }

    /**
     * Aynı çağrı tekrarı yüzünden araç devresi açıldı ya da zaten açık.
     *
     * @param tool              devresi açık katalog araç adı
     * @param retryAfterSeconds devrenin kapanmasına kalan süre (saniye)
     */
    record LoopDetected(String tool, long retryAfterSeconds) implements BudgetDecision {

        public LoopDetected {
            Objects.requireNonNull(tool, "tool");
        }
    }

    /** Redis'e erişilemedi ve {@code on-redis-failure=deny} olduğu için çağrı reddedildi. */
    record Unavailable() implements BudgetDecision {

        public static final Unavailable INSTANCE = new Unavailable();
    }

    /** İstek meta verisindeki {@code vetogate/tokens} değeri geçersiz. */
    record InvalidTokenDeclaration() implements BudgetDecision {

        public static final InvalidTokenDeclaration INSTANCE = new InvalidTokenDeclaration();
    }
}
