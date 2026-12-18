package dev.vetogate.gateway.observability;

import java.util.Map;

/**
 * Supplies the trace propagation headers of the current span, so the gateway can pass the trace
 * on to HTTP upstreams.
 * <p>
 * Implementations return only trace context headers ({@code traceparent}, {@code tracestate} and
 * B3). Baggage is never returned: it can carry values set by the calling agent.
 */
@FunctionalInterface
public interface TraceHeaders {

    /** Returns the headers for the current span, or an empty map when there is none. */
    Map<String, String> current();

    /** Returns an implementation that never adds headers. */
    static TraceHeaders none() {
        return Map::of;
    }
}
