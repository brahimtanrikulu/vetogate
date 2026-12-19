# Vetogate Sample: Embedded Starter

This module shows how an existing Spring Boot application (`OrderServiceApplication`, package
`dev.vetogate.sample.orders`) embeds the full Vetogate MCP security gateway in the same process
by adding a single dependency.

## What this sample demonstrates

- **Host application stays in charge of its own code and routes:** `OrderController` serves
  `GET /orders/{id}` from its own `orders` table, and `HostSecurityConfig` (`@Order(100)`) keeps
  its own `SecurityFilterChain` for `/orders/**`.
- **Zero component scanning into Vetogate:** `OrderServiceApplication` scans only
  `dev.vetogate.sample.orders`. Every Vetogate endpoint (`/mcp`, `/api/approvals`, `/api/audit`,
  `/api/circuits`, and the approval screen at `/approvals/`) is registered by
  `vetogate-spring-boot-starter`'s auto-configuration.
- **Separate Flyway histories:** the host runs its migrations from `db/migration` into
  `flyway_schema_history`, while Vetogate runs its own migrations (`approvals`, `audit_events`)
  into `vetogate_schema_history`.

## The one dependency to add

```xml
<dependency>
    <groupId>dev.vetogate</groupId>
    <artifactId>vetogate-spring-boot-starter</artifactId>
    <version>0.3.0</version>
</dependency>
```

## Minimum configuration

The starter ships sensible defaults (MCP `protocol: MODERN`, `tool-callback-converter: false`,
approval TTLs, budget limits, loop breaker, and audit settings) at the lowest property precedence,
so any host property overrides them. The host only needs to configure:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/orders
    username: orders
    password: secret
  data:
    redis:
      host: localhost
      port: 6379
  ai:
    mcp:
      server:
        modern:
          # Required (>= 32 bytes)
          request-state-secret: ${VETOGATE_REQUEST_STATE_SECRET}
  security:
    oauth2:
      resourceserver:
        jwt:
          # Production token verification (issuer-uri or jwk-set-uri, plus audiences)
          issuer-uri: https://idp.example.com
          audiences: vetogate

vetogate:
  policy:
    location: classpath:sample-policy.yml
  upstreams:
    payments:
      url: http://localhost:8081/mcp
```

For local development only, you can omit `spring.security.oauth2.resourceserver.jwt.*` and set
`vetogate.security.dev-hmac-secret` (HS256, at least 32 bytes), as `src/main/resources/application.yml`
does with public sample values.

## How to run

Requirements: **JDK 25** and **Docker** (Testcontainers starts PostgreSQL and Redis automatically;
the demo payments server from `vetogate-demo-tools` starts in-process during the test).

```bash
./mvnw -pl vetogate-sample-embedded -am verify
```

On Windows:

```powershell
.\mvnw.cmd -pl vetogate-sample-embedded -am verify
```

`EmbeddedStarterTest` verifies:

1. `GET /orders/1` returns `200` with the seeded order JSON (no token required) and `GET /orders/999` returns `404`.
2. `POST /mcp` without a token is rejected with `401`.
3. An authenticated MCP client lists `payments.get_balance` and `gateway.check_approval`, and successfully calls `payments.get_balance`.
4. Both `flyway_schema_history` and `vetogate_schema_history` are populated, and `orders`, `approvals`, and `audit_events` exist.
5. `GET /approvals/` returns `200` HTML from the embedded approval UI.

## Known limits

- **PostgreSQL only:** Vetogate's SQL migrations and repositories rely on PostgreSQL features (`jsonb`, `pg_advisory_xact_lock`, PL/pgSQL trigger).
- **Shares the host's `DataSource` and Redis:** Vetogate uses the host's primary `DataSource` and Redis connection rather than isolated pools.
- **Host must not define its own `JwtDecoder` bean:** Vetogate's agent token validation uses the application's `JwtDecoder`.
- **`@EnableScheduling` is enabled:** Vetogate's auto-configuration turns on Spring scheduling (for approval expiry and audit checkpoints) for the whole application context.
