package dev.vetogate.gateway.upstream;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Upstream MCP sunucuları. Anahtar, katalogdaki namespace olur:
 * {@code payments} upstream'inin {@code get_balance} aracı ajana {@code payments.get_balance} diye görünür.
 * <p>
 * Her upstream ya HTTP ({@code url}) ya da stdio ({@code command}) ile bağlanır, ikisi birden olmaz.
 */
@ConfigurationProperties("vetogate")
public record UpstreamProperties(Map<String, Upstream> upstreams) {

    public UpstreamProperties {
        upstreams = upstreams == null ? Map.of() : new LinkedHashMap<>(upstreams);
        upstreams.forEach(UpstreamProperties::requireValid);
    }

    /**
     * @param url     MCP 2026-07-28 Streamable HTTP uç noktası
     * @param command stdio sunucusunu başlatan komut (gateway alt süreç olarak çalıştırır)
     * @param args    komut argümanları
     * @param env     alt sürecin ek ortam değişkenleri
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
                    "Geçersiz upstream adı: '" + name + "' (küçük harfle başlar; küçük harf, rakam, tire; en çok 32)");
        }
        if ("gateway".equals(name)) {
            throw new IllegalArgumentException(
                    "Geçersiz upstream adı: 'gateway' dahili gateway araçları için ayrılmıştır");
        }
        boolean hasUrl = upstream.url() != null;
        boolean hasCommand = upstream.command() != null && !upstream.command().isBlank();
        if (hasUrl == hasCommand) {
            throw new IllegalArgumentException(
                    "Upstream '" + name + "': 'url' ya da 'command' alanlarından tam olarak biri verilmeli");
        }
        if (hasUrl && !List.of("http", "https").contains(upstream.url().getScheme())) {
            throw new IllegalArgumentException("Upstream '" + name + "': url http ya da https olmalı");
        }
    }
}
