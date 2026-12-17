package dev.vetogate.gateway.upstream;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Upstream MCP sunucuları. Anahtar, katalogdaki namespace olur:
 * {@code payments} upstream'inin {@code get_balance} aracı ajana {@code payments.get_balance} diye görünür.
 */
@ConfigurationProperties("vetogate")
public record UpstreamProperties(Map<String, Upstream> upstreams) {

    public UpstreamProperties {
        upstreams = upstreams == null ? Map.of() : new LinkedHashMap<>(upstreams);
        upstreams.keySet().forEach(UpstreamProperties::requireValidName);
    }

    /** @param url upstream'in MCP 2026-07-28 Streamable HTTP uç noktası */
    public record Upstream(URI url) {
    }

    private static void requireValidName(String name) {
        if (!name.matches("[a-z][a-z0-9-]*")) {
            throw new IllegalArgumentException("Geçersiz upstream adı: '" + name + "' (küçük harf, rakam, tire)");
        }
    }
}
