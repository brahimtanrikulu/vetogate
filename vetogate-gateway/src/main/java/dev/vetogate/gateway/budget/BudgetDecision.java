package dev.vetogate.gateway.budget;

import java.util.Objects;

/** Result of a budget and loop breaker check. */
public sealed interface BudgetDecision {

    /** Call is within budget and loop limits and may proceed. */
    record Allowed(boolean redisFailureAllowed) implements BudgetDecision {

        public static final Allowed INSTANCE = new Allowed(false);

        /** Call was allowed through because Redis was unavailable with {@code on-redis-failure=allow}. */
        public static final Allowed REDIS_FAILURE_ALLOWED = new Allowed(true);
    }

    /**
     * A scope exceeded its call, token, or duration limit.
     *
     * @param scope             scope whose limit was exceeded ({@code session}, {@code agent}, {@code user})
     * @param metric            exceeded metric ({@code calls}, {@code tokens}, {@code duration})
     * @param limit             configured limit (milliseconds for duration)
     * @param retryAfterSeconds seconds remaining until the window resets
     */
    record BudgetExceeded(String scope, String metric, long limit, long retryAfterSeconds)
            implements BudgetDecision {

        public BudgetExceeded {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(metric, "metric");
        }
    }

    /**
     * Tool circuit tripped or is already open due to repeated identical calls.
     *
     * @param tool              catalog tool name with an open circuit
     * @param retryAfterSeconds seconds remaining until the circuit closes
     */
    record LoopDetected(String tool, long retryAfterSeconds) implements BudgetDecision {

        public LoopDetected {
            Objects.requireNonNull(tool, "tool");
        }
    }

    /** Call was denied because Redis was unreachable and {@code on-redis-failure=deny}. */
    record Unavailable() implements BudgetDecision {

        public static final Unavailable INSTANCE = new Unavailable();
    }

    /** The {@code vetogate/tokens} value in request metadata is invalid. */
    record InvalidTokenDeclaration() implements BudgetDecision {

        public static final InvalidTokenDeclaration INSTANCE = new InvalidTokenDeclaration();
    }
}
