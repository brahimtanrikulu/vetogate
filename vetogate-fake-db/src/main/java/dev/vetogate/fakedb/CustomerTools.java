package dev.vetogate.fakedb;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Fake customer tools. Records are kept in memory and fabricated.
 * {@code delete_customer} is the tool the gateway must block in the demo scenario.
 */
@Component
public class CustomerTools {

    private final Map<String, String> customers = new ConcurrentHashMap<>(Map.of(
            "C-1", "Demo Customer One, segment: retail",
            "C-2", "Demo Customer Two, segment: corporate"));

    @McpTool(name = "read_customer", description = "Reads a customer record.")
    public String readCustomer(@McpToolParam(description = "Customer ID, e.g. C-1") String customerId) {
        String customer = customers.get(customerId);
        return customer == null ? "Customer not found: " + customerId : customerId + ": " + customer;
    }

    @McpTool(name = "delete_customer", description = "Permanently deletes a customer record.")
    public String deleteCustomer(@McpToolParam(description = "Customer ID") String customerId) {
        return customers.remove(customerId) == null
                ? "Customer not found: " + customerId
                : "Customer deleted: " + customerId;
    }
}
