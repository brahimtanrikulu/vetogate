package dev.vetogate.demotools.customers;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Demo customer database MCP server for demos and tests (MCP 2026-07-28).
 * <p>
 * Runs over HTTP (8082) by default. With the {@code stdio} profile, it communicates
 * over standard input/output; the gateway launches it as a child process.
 */
@SpringBootApplication
public class CustomerServerApplication {

    public static final String CONFIG_NAME = "demo-customers";

    public static void main(String[] args) {
        ConfigurableApplicationContext app = start(args);
        if (app.getEnvironment().getProperty("spring.ai.mcp.server.stdio", Boolean.class, false)) {
            // In stdio mode the process stays alive via keep-alive; it exits when its parent process terminates.
            ProcessHandle.current().parent().ifPresent(parent ->
                    parent.onExit().thenRun(() -> System.exit(SpringApplication.exit(app))));
        }
    }

    public static ConfigurableApplicationContext start(String... args) {
        return new SpringApplicationBuilder(CustomerServerApplication.class)
                .properties("spring.config.name=" + CONFIG_NAME)
                .run(args);
    }
}
