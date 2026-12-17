package dev.vetogate.gateway.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.vetogate.gateway.upstream.UpstreamClients;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;

import org.springframework.stereotype.Component;

/**
 * Gateway'in araç kataloğu ve tek çağrı noktası.
 * <p>
 * Spring AI'nin varsayılan bellek içi deposunun yerine geçer (o
 * {@code @ConditionalOnMissingBean}). Her {@code tools/list} ve {@code tools/call}
 * çağıranın bağlamıyla ({@link McpRequestContext}) buraya gelir; policy, onay ve
 * audit adımları ileride {@link #forward} çevresine bağlanacak.
 */
@Component
public class GatewayToolRepository implements McpSyncToolRepository {

    static final String SEPARATOR = ".";

    private final UpstreamClients upstreams;

    public GatewayToolRepository(UpstreamClients upstreams) {
        this.upstreams = upstreams;
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        List<McpSchema.Tool> tools = new ArrayList<>();
        upstreams.all().forEach((upstream, client) ->
                upstreamTools(client).forEach(tool -> tools.add(rename(tool, upstream + SEPARATOR + tool.name()))));
        return ToolsPage.of(tools);
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        int dot = name.indexOf(SEPARATOR);
        if (dot <= 0) {
            return null;
        }
        String upstream = name.substring(0, dot);
        String toolName = name.substring(dot + 1);
        Optional<McpSyncClient> client = upstreams.get(upstream);
        if (client.isEmpty()) {
            return null;
        }
        return upstreamTools(client.get()).stream()
                .filter(tool -> tool.name().equals(toolName))
                .findFirst()
                .map(tool -> McpSyncTool.of(rename(tool, name),
                        (ctx, request) -> McpSyncResponse.result(forward(client.get(), toolName, request))))
                .orElse(null);
    }

    /** Çağrıyı upstream'e olduğu gibi iletir; MRTR alanları ({@code inputResponses}, {@code requestState}) korunur. */
    private McpSchema.CallToolOutcome forward(McpSyncClient client, String toolName, McpSchema.CallToolRequest request) {
        var call = client.tool(toolName).arguments(request.arguments() == null ? Map.of() : request.arguments());
        if (request.inputResponses() != null) {
            call = call.inputResponses(request.inputResponses());
        }
        if (request.requestState() != null) {
            call = call.requestState(request.requestState());
        }
        return call.callOnce();
    }

    private static List<McpSchema.Tool> upstreamTools(McpSyncClient client) {
        List<McpSchema.Tool> all = new ArrayList<>();
        String cursor = null;
        do {
            var spec = client.tools();
            if (cursor != null) {
                spec = spec.cursor(cursor);
            }
            McpSchema.ListToolsResult page = spec.list();
            all.addAll(page.tools());
            cursor = page.nextCursor();
        } while (cursor != null);
        return all;
    }

    private static McpSchema.Tool rename(McpSchema.Tool tool, String newName) {
        return new McpSchema.Tool(newName, tool.title(), tool.description(), tool.inputSchema(),
                tool.outputSchema(), tool.annotations(), tool.meta(), tool.icons());
    }
}
