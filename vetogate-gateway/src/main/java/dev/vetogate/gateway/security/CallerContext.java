package dev.vetogate.gateway.security;

import java.util.Objects;
import java.util.Optional;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.server.McpRequestContext;

/**
 * Bir isteği kimin, kimin adına, hangi oturumda yaptığı (ADR-003).
 * <p>
 * HTTP katmanında JWT'den üretilir ve MCP isteğinin bağlamına
 * ({@link McpTransportContext}) konur. Araç kataloğu ve çağrı yolu kimliği yalnız
 * buradan okur.
 *
 * @param agentId       çağıran ajan; JWT'de zorunlu
 * @param onBehalfOf    ajanın adına çalıştığı kullanıcı; yoksa {@code null}
 * @param sessionId     sayaç ve korelasyon anahtarı; yetki vermez
 * @param correlationId bu HTTP isteği için gateway'in ürettiği kimlik
 */
public record CallerContext(String agentId, String onBehalfOf, String sessionId, String correlationId) {

    /** Servlet isteğinde ve MCP bağlamında kullanılan anahtar. */
    public static final String KEY = "vetogate.caller";

    public CallerContext {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(correlationId, "correlationId");
    }

    public static Optional<CallerContext> from(McpTransportContext context) {
        return context != null && context.get(KEY) instanceof CallerContext caller
                ? Optional.of(caller)
                : Optional.empty();
    }

    /**
     * MCP isteğindeki çağıranı döner. Bulunamazsa istek reddedilir (fail-closed):
     * kimliksiz bir isteğin buraya kadar gelmesi yapılandırma hatasıdır.
     */
    public static CallerContext require(McpRequestContext request) {
        return from(request.transportContext())
                .orElseThrow(() -> new IllegalStateException("MCP isteğinde çağıran kimliği yok; istek reddedildi"));
    }
}
