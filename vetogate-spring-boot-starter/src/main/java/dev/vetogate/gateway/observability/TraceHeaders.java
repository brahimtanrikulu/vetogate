package dev.vetogate.gateway.observability;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Supplies the trace propagation headers of the current span, so the gateway can pass the trace
 * on to upstreams: as HTTP headers, and as MCP {@code _meta} keys for every transport.
 * <p>
 * Implementations return only trace context headers ({@code traceparent}, {@code tracestate} and
 * B3). Baggage is never returned: it can carry values set by the calling agent.
 */
@FunctionalInterface
public interface TraceHeaders {

    /** Returns the headers for the current span, or an empty map when there is none. */
    Map<String, String> current();

    /**
     * Returns the W3C trace context of the current span as MCP {@code _meta} entries
     * ({@code traceparent} and {@code tracestate}, reserved by the MCP specification for
     * OpenTelemetry propagation), or an empty map when there is none. B3 headers are not
     * mapped, because MCP reserves only the W3C keys.
     */
    default Map<String, Object> mcpMeta() {
        Map<String, Object> meta = new LinkedHashMap<>();
        current().forEach((key, value) -> {
            String name = key.toLowerCase(Locale.ROOT);
            if (name.equals("traceparent") || name.equals("tracestate")) {
                meta.put(name, value);
            }
        });
        return meta;
    }

    /** Returns an implementation that never adds headers. */
    static TraceHeaders none() {
        return Map::of;
    }
}
