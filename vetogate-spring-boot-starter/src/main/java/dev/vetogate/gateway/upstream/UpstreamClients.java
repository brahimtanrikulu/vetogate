package dev.vetogate.gateway.upstream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import dev.vetogate.gateway.observability.TraceHeaders;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * One modern (2026-07-28) MCP client per upstream.
 * <p>
 * Clients are shared across requests. Caller context is propagated per call via
 * {@link #asCaller} using a {@link ScopedValue}; the correlation ID is forwarded to HTTP
 * upstreams in the {@value CorrelationIdFilter#HEADER} header. Agent tokens are
 * <b>never</b> forwarded to upstreams: upstream authorization is a separate concern.
 * <p>
 * Stdio upstreams are started as child processes at application startup and stopped on shutdown.
 */
@Component
public class UpstreamClients implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(UpstreamClients.class);

    private static final ScopedValue<CallerContext> CALLER = ScopedValue.newInstance();

    /** Transport context key holding the trace headers captured on the calling thread. */
    static final String TRACE_HEADERS_KEY = "vetogate.traceHeaders";

    private final Map<String, McpSyncClient> clients = new LinkedHashMap<>();

    private final List<AutoCloseable> processes = new ArrayList<>();

    private final TraceHeaders traceHeaders;

    public UpstreamClients(UpstreamProperties properties, ObjectProvider<TraceHeaders> traceHeaders) {
        this.traceHeaders = traceHeaders.getIfAvailable(TraceHeaders::none);
        try {
            properties.upstreams().forEach((name, upstream) -> clients.put(name, McpClient
                    .sync(transport(name, upstream))
                    .clientInfo(McpSchema.Implementation.builder("vetogate", "0.3.1").build())
                    .transportContextProvider(this::currentContext)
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

    /** Executes {@code action} with {@code caller} bound as the upstream caller context. */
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
                log.warn("Failed to close stdio upstream", e);
            }
        }
        processes.clear();
    }

    private McpClientTransport transport(String name, UpstreamProperties.Upstream upstream) {
        if (!upstream.isStdio()) {
            return HttpClientMcpTransport.builder(upstream.url())
                    .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) -> {
                        CallerContext.from(context).ifPresent(caller ->
                                headers.set(CorrelationIdFilter.HEADER, caller.correlationId()));
                        if (context.get(TRACE_HEADERS_KEY) instanceof Map<?, ?> trace) {
                            trace.forEach((key, value) -> headers.set(String.valueOf(key), String.valueOf(value)));
                        }
                    }))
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
        log.info("Started stdio upstream '{}': {}", name, upstream.command());
        return transport;
    }

    /**
     * Returns the W3C trace context of the current span as MCP {@code _meta} entries, so stdio
     * upstreams (which get no HTTP headers) can join the trace too. Empty when tracing is off.
     */
    public Map<String, Object> traceMeta() {
        return traceHeaders.mcpMeta();
    }

    // Runs on the calling thread, inside the upstream call's span, so the trace headers are read here.
    private McpTransportContext currentContext() {
        if (!CALLER.isBound()) {
            return McpTransportContext.EMPTY;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(CallerContext.KEY, CALLER.get());
        Map<String, String> trace = traceHeaders.current();
        if (!trace.isEmpty()) {
            values.put(TRACE_HEADERS_KEY, trace);
        }
        return McpTransportContext.create(values);
    }
}
