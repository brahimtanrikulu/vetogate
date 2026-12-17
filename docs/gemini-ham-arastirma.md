# Gemini ham araştırma çıktısı

> Kaynak: Antigravity CLI (`agy`), model gemini-4-hydrogen-high, 17 Aralık 2026.
> Ham veri: doğrulanmamış iddialar içerebilir. Doğrulanmış özet için `ARASTIRMA.md`.

### 1. Rakipler (2026 Sonu Durumu)

Aşağıda mevcut MCP gateway ve ajan guardrail proxy'leri; dil, lisans, GitHub star, 2026 aktivitesi ve istenen 4 çekirdek özellik (**Policy**, **HITL Onay**, **Budget/Rate-Limit/Loop Breaker**, **Hash-Chained Audit**) açısından özetlenmiştir.

* **Docker MCP Gateway** — [github.com/docker/mcp-gateway](https://github.com/docker/mcp-gateway)
  * **Dil / Lisans / Star:** Go (1.24+), MIT, ~1.7k star ([Docker MCP](https://github.com/docker/mcp-gateway)).
  * **2026 Durumu:** Aktif; `docker mcp` CLI plugin ve `code-mode` / dinamik session araçları (`mcp-find`, `mcp-add`) eklendi ([Docker](https://www.docker.com)).
  * **Özellikler:** Cedar policy engine + default-deny (**Var**); `@requireApproval` ile session-içi elicitation onayı (**Kısmi/İstemci içi**, harici Slack/Postgres state machine değil); Docker container sınırları ve custom interceptor hook'ları (**Kısmi**, yerleşik loop breaker yok); standart container/audit log API (**Hash-chained yok**).

* **Microsoft MCP Gateway** — [github.com/microsoft/mcp-gateway](https://github.com/microsoft/mcp-gateway)
  * **Dil / Lisans / Star:** C# (~%73.4), MIT, ~1k star ([Microsoft](https://github.com/microsoft/mcp-gateway)).
  * **2026 Durumu:** Aktif; Kubernetes StatefulSet kontrol düzlemi ve MCP `2026-07-28` stateless uyumu ([Microsoft](https://github.com/microsoft/mcp-gateway)).
  * **Özellikler:** Microsoft Entra ID + app-role RBAC (**Var**); **HITL onay yok**; Redis session/resource paylaşımı var ama **budget/loop breaker yok**; **hash-chained audit yok**.

* **IBM ContextForge** — [github.com/IBM/mcp-context-forge](https://github.com/IBM/mcp-context-forge)
  * **Dil / Lisans / Star:** Python, Apache 2.0, ~3.4k–5.0k+ star ([IBM ContextForge](https://github.com/IBM/mcp-context-forge)).
  * **2026 Durumu:** Çok aktif; v1.1.0 (Ekim 2026), v1.1.2 güvenlik yamaları (Aralık 2026) ve `2026-07-28` header desteği ([IBM ContextForge](https://github.com/IBM/mcp-context-forge)).
  * **Özellikler:** RBAC, guardrail plugin'leri (**Var**); `PendingUserApproval` / admin review akışları (**Kısmi**); rate-limiting middleware ve cycle/timeout korumaları (**Var**); audit correlation için SHA-256 payload hash'leri (**Kısmi**, append-only hash-chain verify endpoint'i değil).

* **Kong AI Gateway (AI MCP Proxy)** — [docs.konghq.com](https://docs.konghq.com)
  * **Dil / Lisans:** Lua (OpenResty/NGINX) + Go plugin SDK; `ai-mcp-proxy` **Enterprise** lisanslı ([Kong](https://konghq.com)).
  * **2026 Durumu:** Aktif; Gateway 3.12+ / AI Gateway 2.0 ile OpenAPI-to-MCP ve passthrough listener.
  * **Özellikler:** AI Policies, ACL, OAuth2 (**Var**); stateless mimari gereği **yerleşik async HITL pause yok**; rate-limiting/metrik (**Var**); Prometheus/log (**Hash-chained yok**).

* **Lasso Security MCP Gateway** — [github.com/lasso-security/mcp-gateway](https://github.com/lasso-security/mcp-gateway)
  * **Dil / Lisans / Star:** Python, MIT, ~400+ star ([Lasso](https://github.com/lasso-security/mcp-gateway)).
  * **2026 Durumu:** Aktif; prompt injection, rug-pull ve PII (`presidio`) plugin'leri.
  * **Özellikler:** Plugin guardrail ve secret masking (**Var**); **HITL onay state machine yok**; temel trafik takibi (`xetrack`), **budget/loop breaker ve hash-chained audit yok**.

* **Envoy AI Gateway (Agent Router)** — [github.com/theagentrouter/agent-router](https://github.com/theagentrouter/agent-router)
  * **Dil / Lisans / Star:** Go (control plane) + Envoy/C++ (data plane), Apache 2.0, ~2.5k star ([Agent Router](https://github.com/theagentrouter/agent-router)).
  * **2026 Durumu:** Eylül 2026'da Agentic AI Foundation altında `Agent Router` adını aldı ([Agent Router](https://github.com/theagentrouter/agent-router)).
  * **Özellikler:** `MCPRoute`, auth ve tool filtering (**Var**); **HITL onay makinesi yok**; token-bazlı global rate limit ve bütçe (**Var**); **hash-chained audit yok**.

* **agentgateway (Linux Foundation / AAIF)** — [github.com/agentgateway/agentgateway](https://github.com/agentgateway/agentgateway) | [agentgateway.dev](https://agentgateway.dev)
  * **Dil / Lisans / Star:** Rust, Apache 2.0, ~6.8k–6.9k star ([agentgateway](https://github.com/agentgateway/agentgateway)).
  * **2026 Durumu:** En hızlı büyüyen OSS MCP/A2A proxy; v1.0.0 (Mart 2026), v1.4.0 (`2026-07-28` spec desteği, Temmuz 2026), v1.8.x (2026 sonu) ([agentgateway](https://github.com/agentgateway/agentgateway)).
  * **Özellikler:** JWT/CEL policy, tool-level RBAC (**Var**); **OSS çekirdekte Postgres/Slack HITL state machine yok**; token/rate limit & bütçe (**Var**); kriptografik/detaylı audit logları (**Kısmi**).

* **Solo.io (kgateway & Solo Enterprise for agentgateway)** — [kgateway.dev](https://kgateway.dev) | [solo.io](https://www.solo.io)
  * **Dil / Lisans:** Go (`kgateway`, Apache 2.0) + Rust (`agentgateway`); Enterprise dağıtım ticari (`2026.7.1`–`2026.12.1`) ([Solo.io](https://www.solo.io)).
  * **Özellikler:** CEL/JWT RBAC, URL-mode elicitation, prompt guards (**Var**); LLM cost visibility (**Var**); **standalone HITL Postgres onay kuyruğu ve hash-chained verify endpoint odaklı değil**.

* **Cloudflare MCP Server Portals** — [Cloudflare MCP Portals Docs](https://developers.cloudflare.com/cloudflare-one/access-controls/ai-controls/mcp-portals/)
  * **Dil / Lisans:** Tescilli SaaS (Cloudflare One / Zero Trust + Workers).
  * **2026 Durumu:** Aktif; Zero Trust Access, DLP, tool aliasing ve token şişmesini azaltan **Code Mode** ([Cloudflare](https://developers.cloudflare.com/cloudflare-one/access-controls/ai-controls/mcp-portals/)).
  * **Özellikler:** Access/DLP policy (**Var**); **HITL onay kuyruğu yok**; edge rate limit (**Var**); Logpush SIEM (**Hash-chained audit yok**). Self-hosted OSS değil.

* **Portkey AI Gateway** — [github.com/Portkey-AI/gateway](https://github.com/Portkey-AI/gateway)
  * **Dil / Lisans / Star:** TypeScript, MIT (open-core), ~13k+ star ([Portkey](https://github.com/Portkey-AI/gateway)).
  * **2026 Durumu:** Aktif; OAuth 2.1 credential injection ve takım bazlı MCP tool izni ([Portkey](https://portkey.ai)).
  * **Özellikler:** Kullanıcı/takım tool erişim kontrolü (**Var**); **HITL approval state machine yok**; LLM budget/rate limit (**Var**); standart log (**Hash-chained audit yok**).

* **MintMCP (yeni adı: Mintive)** — [mintive.com](https://mintive.com)
  * **Dil / Lisans:** Tescilli ticari platform (bazı MCP sunucuları [github.com/mintmcp/servers](https://github.com/mintmcp/servers) altında açık).
  * **2026 Durumu:** 2026 sonunda Mintive olarak rebrand edildi ([Mintive](https://mintive.com)).
  * **Özellikler:** *Mint Guard* JS sandbox/deklaratif policy (**Var**); yüksek riskli araçlarda **HITL onay (Var)**; harcama/limit (**Var**); **hash-chained / kriptografik imzalı tamper-evident audit receipts (Var)**. Fikrinize en yakın ticari rakip.

* **Obot** — [github.com/obot-platform/obot](https://github.com/obot-platform/obot)
  * **Dil / Lisans / Star:** Go (+ Svelte/TS UI), MIT, ~1.1k+ star ([Obot](https://github.com/obot-platform/obot)).
  * **2026 Durumu:** Aktif; Virtual MCP (vMCP) ve Obot Sentry.
  * **Özellikler:** RBAC/vMCP policy (**Var**); **HITL onay makinesi yok**; merkezi audit log (**Hash-chained yok**); **loop breaker yok**.

* **Pomerium** — [github.com/pomerium/pomerium](https://github.com/pomerium/pomerium)
  * **Dil / Lisans / Star:** Go, Apache 2.0 (paketler modified Apache 2.0), ~5.1k+ star ([Pomerium](https://github.com/pomerium/pomerium)).
  * **Özellikler:** Zero-trust, OAuth 2.1 köprüsü, context-aware erişim politikası (**Var**); **HITL tool approval, loop breaker ve hash-chained audit yok**.

* **TrueFoundry MCP Gateway** — [truefoundry.com/mcp-gateway](https://www.truefoundry.com/mcp-gateway) | [docs.truefoundry.com](https://docs.truefoundry.com/docs/ai-gateway/mcp/mcp-gateway)
  * **Dil / Lisans:** Tescilli ticari enterprise platform.
  * **Özellikler:** RBAC/Virtual MCP (**Var**); **MCP Tool Approval (Var)** — `destructiveHint` ve argüman bazlı kural, *Once*/süreli onay, `_meta.approval_status`; **audit log** (hash-chain belgelenmemiş); guardrails (**Var**).

* **Invariant Labs / Snyk (`snyk/agent-scan`)** — [github.com/snyk/agent-scan](https://github.com/snyk/agent-scan)
  * **Dil / Lisans / Star:** Python, Apache 2.0, ~3.3k–3.4k star ([Snyk Agent Scan](https://github.com/snyk/agent-scan)).
  * **2026 Durumu:** Snyk tarafından satın alındı; tool poisoning, rug-pull (hash pinning) ve toxic flow tarayıcısı. Gateway proxy değil, güvenlik tarayıcısı.

* **Operant AI MCP Gateway** — [operant.ai/product/mcp-gateway](https://www.operant.ai/product/mcp-gateway)
  * **Dil / Lisans:** Tescilli ticari ürün. Semantic firewall, inline PII redaction, token rate limit, trust zones; self-hosted OSS değil.

* **Peta (`dunialabs/peta-core` & Peta Desk)** — [github.com/dunialabs/peta-core](https://github.com/dunialabs/peta-core) | [peta.io](https://peta.io)
  * **Dil / Lisans / Star:** TypeScript (+ Node.js/Postgres), **Elastic License 2.0 (ELv2 — source-available, OSI-OSS değil)**, ~60 star ([Peta](https://github.com/dunialabs/peta-core)).
  * **Özellikler:** RBAC/ABAC policy (**Var**); **Peta Desk** ile Slack/Teams/desktop one-click **HITL onay (Var)**; PBKDF2+AES-GCM vault; tamper-evident/scrubbed audit log (**Var**).

* **HumanLayer** — [github.com/humanlayer/humanlayer](https://github.com/humanlayer/humanlayer)
  * **Dil / Lisans / Star:** TypeScript / Go / Python, Apache 2.0, ~13k+ star ([HumanLayer](https://github.com/humanlayer/humanlayer)).
  * **2026 Durumu:** HITL onay SDK/kütüphanesinden multiplayer coding-agent workspace/control plane'e evrildi ([HumanLayer](https://humanlayer.dev)). Genel amaçlı MCP proxy değil.

* **Java / Spring Boot MCP Gateway Repoları (Özel Kontrol):**
  * [ashishgituser/springboot-mcp-gateway](https://github.com/ashishgituser/springboot-mcp-gateway): Spring Boot 3.x/4.x, MIT, **1 star** — RBAC tool discovery, kota, audit/metrik. Erken aşama; HITL state machine veya hash-chain audit yok.
  * [oalles/springai-mcp-gateway](https://github.com/oalles/springai-mcp-gateway): Spring AI, lisans yok, **15 star** — OAuth 2.1 + Streamable HTTP birleştirici referans/eğitim projesi. Policy/HITL/loop-breaker/audit yok.
  * [hudy93/mcp-gateway](https://github.com/hudy93/mcp-gateway): MIT, **~6 star** — Spring Boot routing ve circuit-breaker.
  * `w3z4y4/mcp-gateway`: Spring Boot 3.x API gateway/routing projesi.
  * `AgentPermit4J` (`mat973252/agent-permit4j`, Maven Central `io.github.agentpermit4j`): 1–3 star, lisans dosyası belirsiz; proxy/gateway değil, JVM-içi kütüphane.
  * **Higress** ([higress.ai](https://higress.ai)): CNCF Envoy/Istio tabanlı API-to-MCP gateway (Java backend'ler için öneriliyor ama kendisi Envoy/Go tabanlı).

---

### 2. "Python/TS/Go'da Var, Java'da Sadece Basit Proxy Var" İddiası Doğru mu?

**Evet, doğrulanmış gerçek.**
* Sektör standardı yüksek trafikli/starlı OSS MCP gateway'ler Python ([IBM/mcp-context-forge](https://github.com/IBM/mcp-context-forge), [lasso-security/mcp-gateway](https://github.com/lasso-security/mcp-gateway)), TypeScript ([Portkey-AI/gateway](https://github.com/Portkey-AI/gateway), [dunialabs/peta-core](https://github.com/dunialabs/peta-core)), Go ([docker/mcp-gateway](https://github.com/docker/mcp-gateway), [theagentrouter/agent-router](https://github.com/theagentrouter/agent-router), [obot-platform/obot](https://github.com/obot-platform/obot), [pomerium/pomerium](https://github.com/pomerium/pomerium)), Rust ([agentgateway](https://github.com/agentgateway/agentgateway)) ve C# ([microsoft/mcp-gateway](https://github.com/microsoft/mcp-gateway)) ekosisteminde.
* Java tarafındaki tüm bağımsız OSS MCP gateway repoları 1–15 star bandında kalan referans veya erken-aşama örneklerdir ([springai-mcp-gateway](https://github.com/oalles/springai-mcp-gateway), [springboot-mcp-gateway](https://github.com/ashishgituser/springboot-mcp-gateway), [hudy93/mcp-gateway](https://github.com/hudy93/mcp-gateway)).
* Spring ekosistemi [Spring AI](https://github.com/spring-projects/spring-ai) ve Spring Cloud Gateway ile yalnızca yapı taşları sunar; hazır, self-hosted, governance odaklı bir Java MCP gateway ürünü yoktur.

---

### 3. MCP Spec Durumu (2026 Sonu)

* **Güncel Sürüm:** **`2026-07-28`** ([modelcontextprotocol.io/specification](https://modelcontextprotocol.io/specification)). Önceki yaygın sürüm `2025-11-25` idi.
* **Kritik Değişim (`2026-07-28`):** Protokol çekirdeği **stateless** hale getirildi; geleneksel `initialize` handshake ve `Mcp-Session-Id` kaldırıldı, yerine istek-bazlı header/capability ve `server/discover` geldi ([MCP Spec](https://modelcontextprotocol.io/specification)).
* **Gateway İçin İlgili Özellikler:**
  * **Streamable HTTP:** `2025-03-26`'da legacy HTTP+SSE yerine geldi; `2026-07-28`'de stateless POST/GET akışı standart ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Authorization:** OAuth 2.1 + PKCE (`S256`) ve RFC 8707 **Resource Indicators** (token audience kilidi ile confused-deputy önleme) zorunlu/olgun; MCP auth ile 3. parti API auth ayrımı net ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Elicitation (Form & URL Mode):** `2025-11-25`'te gelen **URL Mode** (`mode: "url"`), hassas onay/OAuth/ödeme akışlarını LLM context dışına (tarayıcıya) taşır. `2026-07-28`'de bu akış stateless **Multi Round-Trip Requests (MRTR)** (`input_required` yanıtı + istemcinin isteği tekrarlaması) modeline geçti ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Tasks (Async):** `2025-11-25`'te deneyseldi; `2026-07-28`'de çekirdekten çıkarılıp **resmi extension** (`tasks/get`, `tasks/update`, `tasks/cancel`) oldu ve strict principal-binding zorunluluğu aldı.
  * **Sampling:** `2025-11-25`'te tool-calling eklense de **`2026-07-28`'de resmen deprecated edildi (SEP-2577)** ([MCP Spec](https://modelcontextprotocol.io/specification)).
  * **Tool Annotations:** `destructiveHint`, `readOnlyHint`, `idempotentHint`, `openWorldHint` (`2025-03-26`'dan beri mevcut). Gateway bunları risk sınıflandırmasında ipucu olarak kullanabilir ama kötü niyetli/eksik sunucuya karşı tek başına güvenmemeli, YAML policy ile override etmelidir.
* **İnsan Onayı Beklerken Bağlantı Nasıl Tutulmalı?**
  * Dakikalar/saatler sürecek insan onayında HTTP bağlantısını Java virtual thread'de açık tutup beklemek **yanlıştır** (proxy/LB timeout ve `2026-07-28` stateless yapıyla çelişir).
  * **Doğru Mimari (Hibrit):**
    1. **Birincil (`2026-07-28` uyumlu):** Gateway `tools/call` isteğini yakalar, Postgres'e `PENDING` kaydeder ve istemciye ya **Tasks extension** task handle'ı (polling) ya da **MRTR / URL-Mode elicitation** (`input_required` + web/Slack onay linki) döner. İnsan onaylayınca ajan onay token'ı / idempotency key ile çağrıyı tamamlar.
    2. **İkincil (Kısa timeout / eski istemci):** İstemci async Task desteklemiyorsa ve onay SLA'sı kısa tutuluyorsa (örn. <30–60 sn), yalnızca bu kısa pencerede virtual thread ile beklenip süre dolunca fail-closed (`EXPIRED`) ile bağlantı kapatılır.

---

### 4. Java Stack Durumu (2026 Sonu)

* **Java 25 LTS:** **16 Eylül 2025'te GA** yayınlandı, aktif üretim LTS sürümüdür (Oracle Premier desteği Eylül 2030'a kadar) ([OpenJDK](https://openjdk.org)).
* **Spring Boot 4.x:** **4.0** Kasım 2025 sonunda çıktı (Spring Framework 7, Jakarta EE 11, modüler auto-configuration, JSpecify null-safety); ardından **4.1** (Haziran 2026) ve **4.2** (Kasım 2026, SSRF `InetAddressFilter` ve OTLP/Observability iyileştirmeleri) yayınlandı ([Spring Boot Blog](https://spring.io/blog)). **Not:** 4.0 OSS desteği Aralık 2026 sonunda bitiyor; doğrudan **Spring Boot 4.2** kullanılmalı.
* **Spring AI & MCP Desteği:** **Spring AI 2.0 GA** (Haziran 2026) ve **Spring AI 2.1.0 GA** (Kasım 2026, Spring Boot 4.2 üzerinde) yayınlandı ([Spring AI Blog](https://spring.io/blog)).
  * `mcp-spring-webmvc` ve `mcp-spring-webflux` artifact'ları `io.modelcontextprotocol.sdk` grubundan `org.springframework.ai` grubuna taşındı (`spring-ai-starter-mcp-server-webmvc`, `spring-ai-starter-mcp-server-webflux`, `spring-ai-starter-mcp-client-webflux`) ([Spring AI](https://github.com/spring-projects/spring-ai)).
  * Altta yatan MCP Java SDK (`io.modelcontextprotocol.sdk:mcp` / `mcp-bom`) `1.0.x`/`2.x` çizgisine geçti; Spring AI 2.1.0 **`2026-07-28` stateless MCP** spec'ini destekliyor ([Spring AI](https://spring.io/blog)).
* **Hazır MCP Gateway / Tool Approval Var mı?**
  * **Tool Approval VAR (ajan-içi):** Spring AI 2.1.0, `ToolCallingManager`, `ToolCallConfirmationRequiredException`, `ToolCallDecision` ve `ToolCallConfirmationPolicy` ile stateless **Tool Call Confirmations** getirdi ([Spring AI](https://spring.io/blog)). Ancak bu Spring AI ajan uygulamasının *kendi içinde* çalışır; Claude Desktop/Cursor veya Python/TS ajanların önüne konan bağımsız bir MCP proxy değildir.
  * **Hazır MCP Gateway YOK:** Spring AI kendi başına multi-server MCP gateway ürünü sunmuyor.

---

### 5. İsim Çakışması ("AgentGate4J" / "AgentGate")

* **`AgentGate` Doğrudan Alınmış:**
  * [github.com/monteslu/agentgate](https://github.com/monteslu/agentgate) / [agentgate.org](https://agentgate.org) (~48 star, ISC, TypeScript): Tam olarak AI ajanları için read-through proxy + **HITL write approval** + **MCP server** sunan açık kaynak proje.
  * [agentgatelabs.com](https://agentgatelabs.com): Ticari ürün/landing sayfası aktif.
  * Ayrıca [agentgateway](https://github.com/agentgateway/agentgateway) (Linux Foundation, ~6.9k star) isim olarak çok yakın.
* **`AgentGate4J`:** GitHub ve Maven Central'da bu isimde yerleşik bir proje/artifact yok; JVM'de benzer isimler mevcut (`AgentPermit4J` / `io.github.agentpermit4j` Maven Central'da, `AgentFlow4J`, `FastMCP4J`).
* **Risk:** **Yüksek marka/arama çakışması.** "AgentGate4J" dendiğinde geliştiriciler bunu `monteslu/agentgate` veya Linux Foundation `agentgateway`'in Java portu sanacaktır. CV/OSS için benzersiz bir isim seçmek (ör. *QuorumGate*, *MCPGuard4J*, *VetoMCP*, *LedgerGate*) çok daha sağlıklı olur.

---

### 6. Karar (Verdict)

* **(a) Portfolio / CV Projesi Olarak:** **Çok mantıklı.** Java 25 + Spring Boot 4.2 + Spring AI 2.1 + Postgres HITL state machine + Redis loop/rate breaker + SHA-256 hash-chain audit + Angular kombinasyonu; özellikle kurumsal Java, fintech ve ERP rollerinde "gerçek sistem tasarımı ve güvenlik mühendisliği" sergileyen güçlü bir vitrindir.
* **(b) OSS Ürün Olarak:** **Genel MCP gateway olarak hayır, dar bir nişte evet.** Genel trafik/OAuth/routing pazarını `agentgateway` (Rust, 6.9k star), `IBM/mcp-context-forge` (Python, 3.4k–5k+ star), `docker/mcp-gateway` (Go) ve ticari tarafta `Mintive` / `TrueFoundry` / `Cloudflare` domine ediyor. Ancak **OSI-uyumlu (Apache 2.0/MIT), self-hosted, Java/JVM kurumsal ekosistemine yerleşik, kriptografik denetlenebilir + HITL odaklı** bir MCP governance proxy yok (en yakın HITL odaklı rakip `Peta` ELv2 lisanslı ve TypeScript; `Mintive`/`TrueFoundry` ise kapalı/ticari).

* **Fark Yaratacak Ana Ayırt Edici (Differentiator):**
  Üç özelliğin tek çatı altında **gerçek üretim disipliniyle** birleşmesi:
  1. **Runtime Schema Pinning (Rug-Pull Koruması):** Upstream MCP server araç şeması/açıklaması hash'i değişirse çağrıyı otomatik bloke et veya `HIGH` risk onayına düşür (`snyk/agent-scan`'in statik yaptığını gateway'de zorunlu kıl).
  2. **Separation-of-Duties + `2026-07-28` Async HITL State Machine:** İsteyen kullanıcı kendisi onaylayamaz; Postgres'te kalıcı `PENDING->APPROVED/REJECTED/EXPIRED` geçişleri + fail-closed timeout + MCP Tasks / URL-mode elicitation.
  3. **Tamper-Evident Audit + Bağımsız Verify Endpoint/CLI:** Her tool call + policy sürümü + onay imzasının SHA-256 zinciri ve `/audit/verify` uç noktası.

* **MVP'de Kesilmesi (Cut) ve Eklenmesi (Add) Gerekenler:**
  * **Kes (Cut):**
    * **MCP Sampling proxy:** `2026-07-28` spec'te deprecated edildi.
    * **LLM routing / token maliyeti:** Portkey/agentgateway alanına girmeyin; sadece `tools/call` + `tools/list` governance katmanında kalın.
    * **Çoklu bildirim kanalı & ağır Angular CRUD:** MVP'de Slack/Teams/Email yerine sadece **Angular Approval Inbox + Webhook (tek Slack adapter)** + Audit Chain Verifier ekranı yapın; YAML policy editörünü MVP'de CLI/GitOps dosyası olarak bırakın.
  * **Ekle / Güncelle (Add):**
    * **Spring Boot 4.2 + Spring AI 2.1.0** (4.0 yerine, destek süresi nedeniyle).
    * **MCP `2026-07-28` Stateless + Tasks Extension / URL-mode elicitation** desteği (uzun bekleyen onaylarda thread kilitlememe).
    * **Parametre bazlı risk kuralı motoruna PII/Secret maskeleme + SSRF/URL allowlist** (Spring Boot 4.2 `InetAddressFilter` ile).
    * **Özgün isim değişikliği** (`AgentGate4J` yerine çakışmasız bir marka).

