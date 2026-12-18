# ADR-012: Tracing with Micrometer Observation and OpenTelemetry

Status: Accepted, 18 December 2026.

## Context

Operators need to see why a call was slow or rejected. Audit records show what was decided; they
do not show where time went. The roadmap asks for OpenTelemetry traces.

## Decisions

**1. The starter depends only on Micrometer Observation.**
- `VetogateObservations` uses the application's `ObservationRegistry`, or a no-op registry when
  the host has none.
- The library stays vendor-neutral. A host chooses OpenTelemetry, Zipkin or nothing.

**2. One trace per tool call.**
The parent observation is `vetogate.tool.call`. Its children:
- `vetogate.policy.evaluate`;
- `vetogate.budget.check`;
- `vetogate.audit.append`;
- `vetogate.upstream.call`;
- `vetogate.approval.wait`;
- `vetogate.approval.decide`.

Low-cardinality keys (`vetogate.tool`, `vetogate.upstream`, `vetogate.decision`, `vetogate.risk`)
also feed metrics. Agent, user, session, correlation ID, rule, policy version and approval ID are
high-cardinality, so they go to traces only.

**3. Never record data.**
Argument values, results, tokens and secrets are never added as key values. A test checks this
with a marker value passed as an argument.

**4. Export only when asked.**
- The standalone gateway adds Spring Boot's OpenTelemetry starter but sets
  `management.tracing.export.enabled=false` and `management.otlp.metrics.export.enabled=false`.
  Without the second setting the starter pushes metrics to `localhost:4318` every minute and logs
  an error each time.
- The `otel` profile turns export on and sends OTLP over HTTP: traces to `VETOGATE_OTLP_ENDPOINT`
  (default `http://localhost:4318/v1/traces`), metrics to `VETOGATE_OTLP_METRICS_ENDPOINT`
  (default `http://localhost:4318/v1/metrics`).
- Sampling is `VETOGATE_TRACE_SAMPLING` (default `1.0`).
- No actuator web endpoint is exposed; the gateway's fallback chain denies `/actuator`.

**5. Logs carry the trace ID** next to the correlation ID.

## Consequences

- **Trace context is passed on to HTTP upstreams** (added 18 December 2026). The MCP client
  transport is not instrumented, so the gateway reads the headers of the `vetogate.upstream.call`
  span on the calling thread and adds them to the upstream request. Only `traceparent`,
  `tracestate` and B3 headers are sent; baggage is left out because the agent can set it.
- **Trace context also goes in the request `_meta`** (added 19 December 2026), for every
  transport, so stdio upstreams can join the trace. MCP 2026-07-28 reserves the `_meta` keys
  `traceparent`, `tracestate` and `baggage` for OpenTelemetry (SEP-414); the gateway sets only the
  first two, from its own upstream-call span. The agent's `_meta` is not forwarded.
- **An incoming trace is also continued from `_meta`** (added 19 December 2026). OpenTelemetry
  MCP instrumentations put `traceparent` in `_meta`, not in a header. When `_meta` carries a valid
  W3C `traceparent` for another trace than the current span, the `vetogate.tool.call` observation
  is created as a receiver (server) observation with that remote parent, so it and its child spans
  join the agent's trace. The HTTP server span stays in its own trace. All-zero IDs, malformed
  values and baggage are ignored; nothing is done when W3C propagation is not active.
- Spring Boot sets up propagation only when tracing export is on. With the default
  `management.tracing.export.enabled=false` the gateway neither continues an incoming trace nor
  passes one on; the `otel` profile turns both on. The starter's dependency on
  `micrometer-tracing` is optional: a host without it gets no trace headers.
- Viewing traces locally needs an OTLP backend (for example Jaeger), which this repository does
  not start.
