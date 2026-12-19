package dev.vetogate.demotools;

import java.util.Arrays;

import dev.vetogate.demotools.customers.CustomerServerApplication;
import dev.vetogate.demotools.payments.PaymentServerApplication;

/**
 * Entry point of the demo tools jar. The first argument picks the MCP server to run:
 * {@code customers} (HTTP on 8082, or stdio with {@code --spring.profiles.active=stdio}) or
 * {@code payments} (HTTP on 8081). The remaining arguments go to Spring Boot.
 */
public final class DemoTools {

    private DemoTools() {
    }

    public static void main(String[] args) {
        String server = args.length > 0 ? args[0] : "";
        String[] rest = args.length > 0 ? Arrays.copyOfRange(args, 1, args.length) : args;
        switch (server) {
            case "customers" -> CustomerServerApplication.main(rest);
            case "payments" -> PaymentServerApplication.main(rest);
            default -> {
                System.err.println("Usage: java -jar vetogate-demo-tools-exec.jar customers|payments [Spring Boot args]");
                System.exit(2);
            }
        }
    }
}
