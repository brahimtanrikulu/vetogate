package dev.vetogate.gateway.upstream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.web.CorrelationIdFilter;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpClientTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * Her upstream için bir modern (2026-07-28) MCP istemcisi.
 * <p>
 * İstemciler paylaşımlıdır. Çağıranın bağlamı her çağrıya {@link #asCaller} ile
 * {@link ScopedValue} üzerinden taşınır; HTTP upstream'lerine korelasyon kimliği
 * {@value CorrelationIdFilter#HEADER} başlığıyla gider. Ajanın token'ı upstream'e
 * <b>iletilmez</b>: upstream yetkilendirmesi ayrı bir konudur (token exchange, sonraki faz).
 * <p>
 * Stdio upstream'leri uygulama açılırken alt süreç olarak başlar, kapanırken durdurulur.
 */
@Component
public class UpstreamClients implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(UpstreamClients.class);

    private static final ScopedValue<CallerContext> CALLER = ScopedValue.newInstance();

    private final Map<String, McpSyncClient> clients = new LinkedHashMap<>();

    private final List<AutoCloseable> processes = new ArrayList<>();

    public UpstreamClients(UpstreamProperties properties) {
        try {
            properties.upstreams().forEach((name, upstream) -> clients.put(name, McpClient
                    .sync(transport(name, upstream))
                    .clientInfo(McpSchema.Implementation.builder("vetogate", "0.1.0").build())
                    .transportContextProvider(UpstreamClients::currentContext)
                    .build()));
        }
        catch (RuntimeException e) {
            destroy();
            throw e;
        }
    }

    public Map<String, McpSyncClient> all() {
        return clients;
    }

    public Optional<McpSyncClient> get(String upstream) {
        return Optional.ofNullable(clients.get(upstream));
    }

    /** {@code action} içindeki upstream çağrıları {@code caller} bağlamını taşır. */
    public <T> T asCaller(CallerContext caller, Supplier<T> action) {
        return ScopedValue.where(CALLER, caller).call(action::get);
    }

    @Override
    public void destroy() {
        for (AutoCloseable process : processes) {
            try {
                process.close();
            }
            catch (Exception e) {
                log.warn("Stdio upstream kapatılamadı", e);
            }
        }
        processes.clear();
    }

    private McpClientTransport transport(String name, UpstreamProperties.Upstream upstream) {
        if (!upstream.isStdio()) {
            return HttpClientMcpTransport.builder(upstream.url())
                    .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) ->
                            CallerContext.from(context).ifPresent(caller ->
                                    headers.set(CorrelationIdFilter.HEADER, caller.correlationId()))))
                    .build();
        }
        ServerParameters parameters = ServerParameters.builder(upstream.command())
                .args(upstream.args())
                .env(upstream.env())
                .build();
        StdioMcpClientTransport transport = StdioMcpClientTransport.builder(parameters)
                .stderrConsumer(line -> log.debug("[{}] {}", name, line))
                .start();
        processes.add(transport);
        log.info("Stdio upstream '{}' başlatıldı: {}", name, upstream.command());
        return transport;
    }

    private static McpTransportContext currentContext() {
        return CALLER.isBound()
                ? McpTransportContext.create(Map.of(CallerContext.KEY, CALLER.get()))
                : McpTransportContext.EMPTY;
    }
}
