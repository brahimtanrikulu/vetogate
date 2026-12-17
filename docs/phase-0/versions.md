# Phase 0 — Pinned versions

Source: Maven Central `maven-metadata.xml`, read on December 17, 2026.

| Component | Version | Note |
|---|---|---|
| Spring Boot | **4.2.0** | GA. OSS support for 4.0 ends on 31.12.2026 |
| Spring AI (BOM) | **2.1.0** | GA, November 19, 2026 |
| MCP Java SDK | **2.2.0** | Version pinned by the Spring AI 2.1.0 BOM (latest is 2.2.1). The modern server requires 2.2.0+ |
| Java | **25 LTS** | Microsoft OpenJDK 25.0.5 installed (winget, 17.12.2026) |
| Maven | **3.9.16** | Official wrapper 3.3.4 (`mvnw`, only-script). 4.0 is still RC |
| MCP specification | **2026-07-28** | ADR-001 |

## Spring AI MCP starters

Source: Spring AI reference docs (Context7).

- `spring-ai-starter-mcp-client`: STDIO, Streamable-HTTP, Stateless Streamable-HTTP.
  If `protocol: MODERN` is given per connection, 2026-07-28 is used. Legacy and modern
  connections can work together in the same application.
- `spring-ai-starter-mcp-server-webmvc`: `spring.ai.mcp.server.protocol=MODERN`
  (WebMVC, WebFlux, STDIO).
- In the modern protocol, if the server asks for input (elicitation), this happens through MRTR: the handler
  returns `InputRequiredResult`, and the client repeats the same call with `inputResponses` and a sealed
  `requestState`.

## Environment

- JDK 25: `C:\Program Files\Microsoft\jdk-25.0.5.103-hotspot`. The default `java` on PATH
  is still 17. `JAVA_HOME` must point to 25 before building.
- Maven: not installed. `mvnw` downloads Maven under `~/.m2/wrapper` on first run.
- **No Docker:** required for Testcontainers (Phase 3 and 6) and the `docker compose` demo.
  It must be installed before Phase 3.
