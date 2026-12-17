package dev.vetogate.fakedb;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Sahte müşteri araçları. Kayıtlar bellekte durur ve uydurmadır.
 * {@code delete_customer} demo senaryosunda gateway'in durdurması gereken araçtır.
 */
@Component
public class CustomerTools {

    private final Map<String, String> customers = new ConcurrentHashMap<>(Map.of(
            "C-1", "Demo Müşteri Bir, segment: bireysel",
            "C-2", "Demo Müşteri İki, segment: kurumsal"));

    @McpTool(name = "read_customer", description = "Bir müşteri kaydını okur.")
    public String readCustomer(@McpToolParam(description = "Müşteri kimliği, örn. C-1") String customerId) {
        String customer = customers.get(customerId);
        return customer == null ? "Müşteri bulunamadı: " + customerId : customerId + ": " + customer;
    }

    @McpTool(name = "delete_customer", description = "Bir müşteri kaydını kalıcı olarak siler.")
    public String deleteCustomer(@McpToolParam(description = "Müşteri kimliği") String customerId) {
        return customers.remove(customerId) == null
                ? "Müşteri bulunamadı: " + customerId
                : "Müşteri silindi: " + customerId;
    }
}
