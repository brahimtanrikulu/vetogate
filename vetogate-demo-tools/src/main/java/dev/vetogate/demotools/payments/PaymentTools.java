package dev.vetogate.demotools.payments;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Demo payment tools. No real money moves; in-memory balances are updated instead.
 * {@code refund_payment} is the tool the gateway must block in the demo scenario.
 */
@Component
public class PaymentTools {

    private final Map<String, BigDecimal> balances = new ConcurrentHashMap<>(Map.of(
            "ACC-1", new BigDecimal("1500.00"),
            "ACC-2", new BigDecimal("320.50")));

    @McpTool(name = "get_balance", description = "Returns the balance of an account.")
    public String getBalance(@McpToolParam(description = "Account ID, e.g. ACC-1") String accountId) {
        BigDecimal balance = balances.get(accountId);
        return balance == null ? "Account not found: " + accountId : accountId + " balance: " + balance;
    }

    @McpTool(name = "refund_payment", description = "Refunds a payment and returns a refund ID.")
    public String refundPayment(
            @McpToolParam(description = "Account ID") String accountId,
            @McpToolParam(description = "Refund amount") double amount) {
        balances.merge(accountId, BigDecimal.valueOf(amount), BigDecimal::add);
        return "Refund processed: " + accountId + " " + amount + " (refund " + UUID.randomUUID() + ")";
    }
}
