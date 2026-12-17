package dev.vetogate.fakepayments;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Sahte ödeme araçları. Gerçek para hareketi yok; bellekteki bakiyeler değişir.
 * {@code refund_payment} demo senaryosunda gateway'in durdurması gereken araçtır.
 */
@Component
public class PaymentTools {

    private final Map<String, BigDecimal> balances = new ConcurrentHashMap<>(Map.of(
            "ACC-1", new BigDecimal("1500.00"),
            "ACC-2", new BigDecimal("320.50")));

    @McpTool(name = "get_balance", description = "Bir hesabın bakiyesini döner.")
    public String getBalance(@McpToolParam(description = "Hesap kimliği, örn. ACC-1") String accountId) {
        BigDecimal balance = balances.get(accountId);
        return balance == null ? "Hesap bulunamadı: " + accountId : accountId + " bakiye: " + balance;
    }

    @McpTool(name = "refund_payment", description = "Bir ödemeyi iade eder ve iade kimliği döner.")
    public String refundPayment(
            @McpToolParam(description = "Hesap kimliği") String accountId,
            @McpToolParam(description = "İade tutarı") double amount) {
        balances.merge(accountId, BigDecimal.valueOf(amount), BigDecimal::add);
        return "İade yapıldı: " + accountId + " " + amount + " (refund " + UUID.randomUUID() + ")";
    }
}
