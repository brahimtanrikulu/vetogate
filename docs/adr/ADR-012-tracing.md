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

- The trace context is not yet passed on to upstream MCP servers, because the MCP client
  transport is not instrumented. Upstream spans are not linked to the gateway's trace.
- Viewing traces locally needs an OTLP backend (for example Jaeger), which this repository does
  not start.
