package dev.vetogate.gateway.upstream;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.budget.BudgetService;
import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * Upstream MCP sunucularına araç çağrısı ileten ortak bileşen.
 * <p>
 * Hem doğrudan ({@code LOW}/{@code MEDIUM}) çağrılar hem de insan onayından geçen
 * ({@code HIGH}) yürütmeler burayı kullanır; korelasyon kimliği her zaman yürütme
 * anındaki {@link CallerContext} üzerinden upstream'e taşınır.
 */
@Component
public class UpstreamInvoker {

    private static final Logger log = LoggerFactory.getLogger(UpstreamInvoker.class);

    private final UpstreamClients upstreams;

    private final BudgetService budgetService;

    public UpstreamInvoker(UpstreamClients upstreams, BudgetService budgetService) {
        this.upstreams = upstreams;
        this.budgetService = budgetService;
    }

    /**
     * Çağrıyı upstream'e olduğu gibi iletir; MRTR alanları ({@code inputResponses},
     * {@code requestState}) korunur. Protokol hataları ({@link McpException}) ajana
     * doğrudan iletilir; bağlantı/zaman aşımı hataları güvenli hata sonucuna çevrilir.
     */
    public McpSchema.CallToolOutcome forward(
            CallerContext caller,
            String upstream,
            String upstreamTool,
            McpSchema.CallToolRequest request) {
        McpSyncClient client = requireClient(upstream);
        long startNanos = System.nanoTime();
        try {
            return upstreams.asCaller(caller, () -> {
                var call = client.tool(upstreamTool)
                        .arguments(request.arguments() == null ? Map.of() : request.arguments());
                if (request.inputResponses() != null) {
                    call = call.inputResponses(request.inputResponses());
                }
                if (request.requestState() != null) {
                    call = call.requestState(request.requestState());
                }
                return call.callOnce();
            });
        }
        catch (McpException e) {
            // Upstream'in protokol hatası (ör. geçersiz parametre) ajana olduğu gibi döner.
            throw e;
        }
        catch (RuntimeException e) {
            // Bağlantı ya da zaman aşımı: ayrıntı ajana sızmaz, log'da korelasyon kimliğiyle bulunur.
            log.warn("Upstream '{}' çağrısı başarısız: {}", upstream, e.toString());
            return McpSchema.CallToolResult.builder()
                    .addContent(McpSchema.TextContent.builder(
                            "Upstream '" + upstream + "' şu anda yanıt vermiyor. Korelasyon: " + caller.correlationId())
                            .build())
                    .isError(true)
                    .build();
        }
        finally {
            recordElapsed(caller, startNanos);
        }
    }

    /**
     * Kaydedilmiş argümanlarla tek turlu upstream çağrısı yapar (onaylı yürütmeler için).
     * Hatalar çağıran servise fırlatılır ki yürütme durumu fail-closed olarak kaydedilebilsin.
     */
    public McpSchema.CallToolOutcome call(
            CallerContext caller,
            String upstream,
            String upstreamTool,
            Map<String, Object> arguments) {
        McpSyncClient client = requireClient(upstream);
        Map<String, Object> safeArgs = arguments == null ? Map.of() : arguments;
        long startNanos = System.nanoTime();
        try {
            return upstreams.asCaller(caller, () -> client.tool(upstreamTool)
                    .arguments(safeArgs)
                    .callOnce());
        }
        finally {
            recordElapsed(caller, startNanos);
        }
    }

    private void recordElapsed(CallerContext caller, long startNanos) {
        long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        budgetService.recordDuration(caller, elapsedMs);
    }

    private McpSyncClient requireClient(String upstream) {
        return upstreams.get(upstream)
                .orElseThrow(() -> new IllegalStateException("Upstream bulunamadı: " + upstream));
    }
}
