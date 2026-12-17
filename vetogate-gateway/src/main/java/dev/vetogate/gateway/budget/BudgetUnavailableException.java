package dev.vetogate.gateway.budget;

/** Redis'e ulaşılamadığında yönetim uç noktalarında 503 döndürmek için kullanılır. */
public class BudgetUnavailableException extends RuntimeException {

    public BudgetUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
