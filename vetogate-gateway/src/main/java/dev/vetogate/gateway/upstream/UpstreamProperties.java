package dev.vetogate.gateway.upstream;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Upstream MCP servers. Each key becomes the namespace in the catalog:
 * the {@code get_balance} tool on upstream {@code payments} is exposed as {@code payments.get_balance}.
 * <p>
 * Each upstream connects via either HTTP ({@code url}) or stdio ({@code command}), never both.
 */
@ConfigurationProperties("vetogate")
public record UpstreamProperties(Map<String, Upstream> upstreams) {

    public UpstreamProperties {
        upstreams = upstreams == null ? Map.of() : new LinkedHashMap<>(upstreams);
        upstreams.forEach(UpstreamProperties::requireValid);
    }

    /**
     * @param url     MCP 2026-07-28 Streamable HTTP endpoint
     * @param command command launching the stdio server (spawned by the gateway as a child process)
     * @param args    command arguments
     * @param env     additional environment variables for the child process
     */
    public record Upstream(URI url, String command, List<String> args, Map<String, String> env) {

        public Upstream {
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }

        public boolean isStdio() {
            return command != null;
        }
    }

    private static void requireValid(String name, Upstream upstream) {
        if (!name.matches("[a-z][a-z0-9-]{0,31}")) {
            throw new IllegalArgumentException(
                    "Invalid upstream name: '" + name + "' (must start with a lowercase letter; lowercase letters, digits, hyphens; max 32)");
        }
        if ("gateway".equals(name)) {
            throw new IllegalArgumentException(
                    "Invalid upstream name: 'gateway' is reserved for internal gateway tools");
        }
        boolean hasUrl = upstream.url() != null;
        boolean hasCommand = upstream.command() != null && !upstream.command().isBlank();
        if (hasUrl == hasCommand) {
            throw new IllegalArgumentException(
                    "Upstream '" + name + "': exactly one of 'url' or 'command' must be provided");
        }
        if (hasUrl && !List.of("http", "https").contains(upstream.url().getScheme())) {
            throw new IllegalArgumentException("Upstream '" + name + "': url must use http or https");
        }
    }
}
