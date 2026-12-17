# Faz 0 — Sabitlenen sürümler

Kaynak: Maven Central `maven-metadata.xml`, 17 Aralık 2026'da okundu.

| Bileşen | Sürüm | Not |
|---|---|---|
| Spring Boot | **4.2.0** | GA. 4.0'ın OSS desteği 31.12.2026'da bitiyor |
| Spring AI (BOM) | **2.1.0** | GA, 19 Kasım 2026 |
| MCP Java SDK | **2.2.0** | Spring AI 2.1.0 BOM'unun sabitlediği sürüm (en yenisi 2.2.1). Modern sunucu 2.2.0+ ister |
| Java | **25 LTS** | Microsoft OpenJDK 25.0.5 kuruldu (winget, 17.12.2026) |
| Maven | **3.9.16** | Resmi wrapper 3.3.4 (`mvnw`, only-script). 4.0 henüz RC |
| MCP spesifikasyonu | **2026-07-28** | ADR-001 |

## Spring AI MCP starter'ları

Kaynak: Spring AI referans belgeleri (Context7).

- `spring-ai-starter-mcp-client`: STDIO, Streamable-HTTP, Stateless Streamable-HTTP.
  Bağlantı başına `protocol: MODERN` verilirse 2026-07-28 kullanılır. Eski ve modern
  bağlantılar aynı uygulamada birlikte çalışabilir.
- `spring-ai-starter-mcp-server-webmvc`: `spring.ai.mcp.server.protocol=MODERN`
  (WebMVC, WebFlux, STDIO).
- Modern protokolde sunucu girdi isterse (elicitation) bu MRTR ile olur: handler
  `InputRequiredResult` döner, istemci aynı çağrıyı `inputResponses` ve mühürlü
  `requestState` ile tekrarlar.

## Ortam

- JDK 25: `C:\Program Files\Microsoft\jdk-25.0.5.103-hotspot`. PATH'teki varsayılan
  `java` hâlâ 17. Derlemeden önce `JAVA_HOME` 25'i göstermeli.
- Maven: kurulum yok. `mvnw` ilk çalıştırmada Maven'ı `~/.m2/wrapper` altına indirir.
- **Docker yok:** Testcontainers (Faz 3 ve 6) ve `docker compose` demosu için gerekli.
  Faz 3'ten önce kurulması gerekiyor.
