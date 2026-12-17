package dev.vetogate.gateway.catalog;

import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.policy.Effect;
import dev.vetogate.gateway.policy.PolicyEngine;
import dev.vetogate.gateway.policy.Risk;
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
 * reddedilir; görünürlük ve çağrı kararları {@link PolicyEngine} ile uygulanır.
 */
@Component
public class GatewayToolRepository implements McpSyncToolRepository {

    private static final Logger log = LoggerFactory.getLogger(GatewayToolRepository.class);

    private final UpstreamToolCatalog catalog;

    private final UpstreamClients upstreams;

    private final PolicyEngine policy;

    public GatewayToolRepository(UpstreamToolCatalog catalog, UpstreamClients upstreams, PolicyEngine policy) {
        this.catalog = catalog;
        this.upstreams = upstreams;
        this.policy = policy;
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        CallerContext caller = CallerContext.require(context);
        List<McpSchema.Tool> visible = catalog.all().stream()
                .filter(tool -> policy.isVisible(caller, tool.name()))
                .toList();
        return ToolsPage.of(visible);
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        CallerContext caller = CallerContext.require(context);
        if (!policy.isVisible(caller, name)) {
            return null;
        }
        return catalog.find(name)
                .map(entry -> McpSyncTool.of(entry.definition(),
                        (ctx, request) -> McpSyncResponse.result(handle(CallerContext.require(ctx), entry, request))))
                .orElse(null);
    }

    /** Politika ve risk kararını uygular; yalnız izinli ve onay gerektirmeyen çağrıları iletir. */
    private McpSchema.CallToolOutcome handle(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
        String toolName = entry.definition().name();
        Decision decision = policy.evaluate(caller, toolName, request.arguments(),
                entry.definition().annotations(), entry.pinFloor());
        String ruleLabel = decision.ruleId() == null ? "yok" : decision.ruleId();

        log.info("tools/call {} agent={} on_behalf_of={} session={} correlation={} decision={} risk={} rule={} policy={}",
                toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(), caller.correlationId(),
                decision.effect(), decision.risk(), ruleLabel, decision.policyVersion());

        if (decision.effect() == Effect.DENY) {
            log.info("Çağrı politika tarafından reddedildi: tool={} rule={} sebep={} correlation={}",
                    toolName, ruleLabel, decision.reason(), caller.correlationId());
            return errorResult("Politika reddetti (kural: " + ruleLabel
                    + ", sürüm: " + decision.policyVersion() + "). Korelasyon: " + caller.correlationId());
        }
        if (decision.risk() == Risk.HIGH) {
            log.warn("Yüksek riskli çağrı insan onayı etkin olmadığı için reddedildi: tool={} rule={} correlation={}",
                    toolName, ruleLabel, caller.correlationId());
            return errorResult("Bu çağrı insan onayı gerektiriyor; onay akışı henüz etkin değil (kural: "
                    + ruleLabel + ", sürüm: " + decision.policyVersion() + "). Korelasyon: " + caller.correlationId());
        }
        if (decision.risk() == Risk.MEDIUM) {
            log.warn("Orta riskli çağrı iletiliyor: tool={} agent={} rule={} correlation={}",
                    toolName, caller.agentId(), ruleLabel, caller.correlationId());
        }
        return forward(caller, entry, request);
    }

    /** Çağrıyı upstream'e olduğu gibi iletir; MRTR alanları ({@code inputResponses}, {@code requestState}) korunur. */
    private McpSchema.CallToolOutcome forward(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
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
            return errorResult("Upstream '" + entry.upstream()
                    + "' şu anda yanıt vermiyor. Korelasyon: " + caller.correlationId());
        }
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .isError(true)
                .build();
    }
}
