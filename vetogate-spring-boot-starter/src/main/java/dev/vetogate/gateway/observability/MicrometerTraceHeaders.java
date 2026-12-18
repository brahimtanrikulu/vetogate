package dev.vetogate.gateway.observability;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;

import org.springframework.beans.factory.ObjectProvider;

/**
 * {@link TraceHeaders} backed by Micrometer Tracing.
 * <p>
 * The tracer and propagator are looked up on each call, so this works whether or not the host
 * application configures tracing. Only W3C trace context and B3 headers are kept.
 */
public final class MicrometerTraceHeaders implements TraceHeaders {

    private final ObjectProvider<Tracer> tracer;

    private final ObjectProvider<Propagator> propagator;

    public MicrometerTraceHeaders(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.propagator = Objects.requireNonNull(propagator, "propagator");
    }

    @Override
    public Map<String, String> current() {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        if (currentTracer == null || currentPropagator == null) {
            return Map.of();
        }
        Span span = currentTracer.currentSpan();
        if (span == null) {
            return Map.of();
        }
        Map<String, String> headers = new LinkedHashMap<>();
        currentPropagator.inject(span.context(), headers, (carrier, key, value) -> {
            if (carrier != null && key != null && value != null && isTraceContextHeader(key)) {
                carrier.put(key, value);
            }
        });
        return Map.copyOf(headers);
    }

    static boolean isTraceContextHeader(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("traceparent") || lower.equals("tracestate") || lower.equals("b3")
                || lower.startsWith("x-b3-");
    }
}
