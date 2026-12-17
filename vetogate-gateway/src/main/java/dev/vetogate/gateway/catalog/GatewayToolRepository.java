package dev.vetogate.gateway.catalog;

import java.util.Map;

import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.upstream.UpstreamClients;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

/**
 * Gateway'in araç kataloğu ve tek çağrı noktası.
 * <p>
 * Spring AI'nin varsayılan bellek içi deposunun yerine geçer (o
 * {@code @ConditionalOnMissingBean}). Her {@code tools/list} ve {@code tools/call}
 * çağıranın bağlamıyla ({@link McpRequestContext}) buraya gelir. Kimliği olmayan istek
 * reddedilir. Policy, onay ve audit adımları ileride {@link #forward} çevresine bağlanacak.
 */
@Component
public class GatewayToolRepository implements McpSyncToolRepository {

    private static final Logger log = LoggerFactory.getLogger(GatewayToolRepository.class);

    private final UpstreamToolCatalog catalog;

    private final UpstreamClients upstreams;

    public GatewayToolRepository(UpstreamToolCatalog catalog, UpstreamClients upstreams) {
        this.catalog = catalog;
        this.upstreams = upstreams;
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        CallerContext.require(context);
        return ToolsPage.of(catalog.all());
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        CallerContext.require(context);
        return catalog.find(name)
                .map(entry -> McpSyncTool.of(entry.definition(),
                        (ctx, request) -> McpSyncResponse.result(forward(CallerContext.require(ctx), entry, request))))
                .orElse(null);
    }

    /** Çağrıyı upstream'e olduğu gibi iletir; MRTR alanları ({@code inputResponses}, {@code requestState}) korunur. */
    private McpSchema.CallToolOutcome forward(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
        log.info("tools/call {} agent={} on_behalf_of={} session={} correlation={}", entry.definition().name(),
                caller.agentId(), caller.onBehalfOf(), caller.sessionId(), caller.correlationId());
        McpSyncClient client = upstreams.get(entry.upstream()).orElseThrow();
        try {
            return upstreams.asCaller(caller, () -> {
                var call = client.tool(entry.upstreamName())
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
            log.warn("Upstream '{}' çağrısı başarısız: {}", entry.upstream(), e.toString());
            return McpSchema.CallToolResult.builder()
                    .addContent(McpSchema.TextContent.builder("Upstream '" + entry.upstream()
                            + "' şu anda yanıt vermiyor. Korelasyon: " + caller.correlationId()).build())
                    .isError(true)
                    .build();
        }
    }
}
