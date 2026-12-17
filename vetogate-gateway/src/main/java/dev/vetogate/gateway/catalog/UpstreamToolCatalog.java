package dev.vetogate.gateway.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import dev.vetogate.gateway.policy.PinChangeAction;
import dev.vetogate.gateway.policy.PolicyProperties;
import dev.vetogate.gateway.policy.Risk;
import dev.vetogate.gateway.upstream.UpstreamClients;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.stereotype.Component;

/**
 * Upstream araç listelerinin önbelleği.
 * <p>
 * Her upstream'in listesi {@code vetogate.catalog.ttl} süresince saklanır; böylece her
 * {@code tools/call} upstream'e ek bir {@code tools/list} isteği göndermez. Ulaşılamayan
 * upstream katalogdan düşer, diğerleri çalışmaya devam eder; hata önbelleğe alınmaz.
 * <p>
 * Katalog adı {@code upstream.tool} olur. MCP'nin araç adı kuralına uymayan ya da aynı
 * upstream'de tekrar eden araçlar katalogdan çıkarılır. Her fetch'te araçların parmak izi
 * {@link ToolPinRegistry} ile doğrulanır; değişen araçlar ayara göre katalogdan çıkarılır
 * ({@code block}) ya da {@link Risk#HIGH} taban riskiyle işaretlenir ({@code high}).
 */
@Component
public class UpstreamToolCatalog {

    static final String SEPARATOR = ".";

    /** MCP araç adı kuralı: 1-128 karakter; harf, rakam, '_', '-', '.'. */
    private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

    private static final Logger log = LoggerFactory.getLogger(UpstreamToolCatalog.class);

    private final UpstreamClients upstreams;

    private final Duration ttl;

    private final ToolPinRegistry pinRegistry;

    private final PinChangeAction onPinChange;

    private final Clock clock;

    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    public UpstreamToolCatalog(
            UpstreamClients upstreams,
            CatalogProperties properties,
            ToolPinRegistry pinRegistry,
            PolicyProperties policyProperties,
            Optional<Clock> clock) {
        this.upstreams = upstreams;
        this.ttl = properties.ttl();
        this.pinRegistry = pinRegistry;
        this.onPinChange = policyProperties.onPinChange();
        this.clock = clock.orElse(Clock.systemUTC());
    }

    /** Tüm upstream'lerin araçları, katalog adlarıyla, upstream sırasına göre. */
    public List<McpSchema.Tool> all() {
        List<McpSchema.Tool> tools = new ArrayList<>();
        upstreams.all().keySet().forEach(upstream ->
                entries(upstream).values().forEach(entry -> tools.add(entry.definition())));
        return tools;
    }

    /** Katalog adıyla tek araç; yoksa boş. */
    public Optional<Entry> find(String catalogName) {
        int dot = catalogName.indexOf(SEPARATOR);
        if (dot <= 0) {
            return Optional.empty();
        }
        String upstream = catalogName.substring(0, dot);
        if (upstreams.get(upstream).isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(entries(upstream).get(catalogName));
    }

    /**
     * @param upstream     upstream adı
     * @param upstreamName aracın upstream'deki adı
     * @param definition   ajana gösterilen tanım (katalog adıyla)
     * @param pinFloor     schema pin taban riski ({@link Risk#LOW} normal, {@link Risk#HIGH} değişmiş)
     */
    public record Entry(String upstream, String upstreamName, McpSchema.Tool definition, Risk pinFloor) {
    }

    private Map<String, Entry> entries(String upstream) {
        Instant now = clock.instant();
        Snapshot cached = snapshots.get(upstream);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return cached.entries();
        }
        Optional<Map<String, Entry>> fetched = fetch(upstream);
        fetched.ifPresent(entries -> snapshots.put(upstream, new Snapshot(entries, now.plus(ttl))));
        return fetched.orElse(Map.of());
    }

    private Optional<Map<String, Entry>> fetch(String upstream) {
        McpSyncClient client = upstreams.get(upstream).orElseThrow();
        try {
            Map<String, Entry> entries = new LinkedHashMap<>();
            Set<String> seen = new HashSet<>();
            for (McpSchema.Tool tool : listAllPages(client)) {
                String catalogName = upstream + SEPARATOR + tool.name();
                if (!TOOL_NAME.matcher(catalogName).matches()) {
                    log.warn("Upstream '{}': geçersiz araç adı katalogdan çıkarıldı: '{}'", upstream, tool.name());
                    continue;
                }
                if (!seen.add(catalogName)) {
                    log.warn("Upstream '{}': tekrar eden araç adı yok sayıldı: '{}'", upstream, tool.name());
                    continue;
                }
                ToolPinRegistry.PinStatus pinStatus = pinRegistry.check(catalogName, tool);
                if (pinStatus == ToolPinRegistry.PinStatus.CHANGED) {
                    if (onPinChange == PinChangeAction.BLOCK) {
                        continue;
                    }
                    entries.put(catalogName,
                            new Entry(upstream, tool.name(), rename(tool, catalogName), Risk.HIGH));
                }
                else {
                    entries.put(catalogName,
                            new Entry(upstream, tool.name(), rename(tool, catalogName), Risk.LOW));
                }
            }
            return Optional.of(Collections.unmodifiableMap(entries));
        }
        catch (RuntimeException e) {
            log.warn("Upstream '{}' araç listesi alınamadı, katalogdan geçici olarak düştü: {}", upstream,
                    e.toString());
            return Optional.empty();
        }
    }

    private static List<McpSchema.Tool> listAllPages(McpSyncClient client) {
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

    private record Snapshot(Map<String, Entry> entries, Instant expiresAt) {
    }

    /** @param ttl upstream araç listesinin önbellekte kalma süresi */
    @ConfigurationProperties("vetogate.catalog")
    public record CatalogProperties(@DefaultValue("30s") Duration ttl) {
    }
}
