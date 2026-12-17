# AgentGate4J — fikir araştırması

Tarih: 17 Aralık 2026. Yöntem: Gemini derin araştırması (`agy`, gemini-4-hydrogen-high;
ham çıktı: [gemini-ham-arastirma.md](gemini-ham-arastirma.md)) ve Claude web taraması.
Plana etki eden iddialar iki kaynaktan çapraz kontrol edildi. Tek kaynağa dayanan iddialar
**(doğrulanmadı)** diye işaretli.

## 1. Karar

| Soru | Cevap |
|---|---|
| Portföy/CV projesi olarak | **Mantıklı** |
| Genel OSS MCP gateway ürünü olarak | **Hayır**, alan dolu |
| Dar niş ürün olarak | **Belki**: JVM, self-hosted, HITL + doğrulanabilir audit |
| İsim "AgentGate4J" | **Değişmeli** |

Gerekçe: Fikrin kendisi yeni değil, ama değeri yenilikte değil mühendislik derinliğinde.
Projede şunlar gösterilebilir:

- kalıcı onay durum makinesi,
- fail-closed davranış,
- görevler ayrılığı,
- doğrulanabilir audit,
- Testcontainers ile kanıtlanmış davranış.

Kurumsal Java ve fintech mülakatlarında bunların her biri konuşulacak gerçek bir karar.

Ürün olarak boş kalan tek alan şu: OSI lisanslı, self-hosted, JVM ekosistemine oturan,
insan onayı ve doğrulanabilir audit odaklı bir MCP gateway yok. En yakın rakipler ya kapalı
(Mintive, TrueFoundry) ya da ELv2 lisanslı ve TypeScript ile yazılmış (Peta).

## 2. Rakipler (dar liste)

Genel MCP gateway'ler (HITL onay durum makinesi yok):

- **agentgateway**: Linux Foundation, Rust, ~6.9k★, policy ve rate limit var.
  [agentgateway.dev](https://agentgateway.dev/)
- **IBM ContextForge**: Python, Apache-2.0, 40+ plugin, audit var.
  [GitHub](https://github.com/IBM/mcp-context-forge),
  [plugin'ler](https://ibm.github.io/mcp-context-forge/using/plugins/plugins/)
- **Docker MCP Gateway**: Go, MIT. Cedar policy ve oturum içi onay var (doğrulanmadı).
  [GitHub](https://github.com/docker/mcp-gateway)
- **Microsoft MCP Gateway**: C#, Entra RBAC. [GitHub](https://github.com/microsoft/mcp-gateway)
- **Kong** (Enterprise), **Portkey**, **Obot**, **Pomerium**, **Lasso**, **Cloudflare**
  (ayrıntı: ham çıktı).

İnsan onayı (HITL) olanlar, yani doğrudan rakipler:

- **TrueFoundry**: ticari. Onay kuralları `destructiveHint` ve argümanlara göre çalışıyor,
  onay süreli. [Belge](https://www.truefoundry.com/docs/ai-gateway/mcp/mcp-tool-approval)
- **Permit MCP Gateway**: HITL yalnız Enterprise planında.
  [Belge](https://docs.permit.io/permit-mcp-gateway/human-in-the-loop)
- **Mintive** (eski adı MintMCP, Ekim 2026): ticari, onay ve "tamper-proof audit" iddiası var.
  [Duyuru](https://www.mintmcp.com/blog/meet-mintive)
- **Peta**: TypeScript, ELv2 lisanslı (OSI değil), Slack/Teams onayı (doğrulanmadı).
  [GitHub](https://github.com/dunialabs/peta-core)
- **arbit**: Rust, MIT. Onay REST API'si ve audit var. [docs.rs](https://docs.rs/crate/arbit/0.17.0)
- **Bifrost**: Go, approval ve audit var.
  [DEV yazısı](https://dev.to/kuldeep_paul/controlling-mcp-tool-execution-a-gateway-level-approach-with-bifrost-5905)

## 3. "Java'da sadece basit proxy var" iddiası

**Doğru.** Bulunan Java/Spring MCP gateway'lerin hepsi erken aşamada. Hiçbirinde HITL
durum makinesi ya da hash zincirli audit yok:

- `ashishgituser/springboot-mcp-gateway` (~1★) ve Maven Central'daki
  [mcp-gateway-spring-boot-starter](https://central.sonatype.com/artifact/io.github.ashishgituser/mcp-gateway-spring-boot-starter):
  araç adına göre kural ve kota.
- `oalles/springai-mcp-gateway` (~15★): OAuth 2.1 referans/eğitim projesi.
- [Nexus](https://github.com/moneshvenkul/Nexus): Spring Boot iskeleti, kısmen TODO.
- `hudy93/mcp-gateway`: routing ve circuit breaker.
- [datacline/secure-mcp-gateway](https://github.com/datacline/secure-mcp-gateway):
  Java mı Python mı, kaynaklar çelişiyor.

İstisna: WSO2 API platformu (Java tabanlı) yazma yetkili MCP araçlarını yönetebiliyor.
Ancak bu ayrı bir MCP gateway değil, büyük bir API platformunun özelliği.
[WSO2](https://wso2.com/api-platform/learn/govern-write-capable-mcp-tools-at-the-gateway-in-wso2-api-platform)

## 4. İsim riski

"AgentGate" adı şu projelerde kullanılıyor:

- `monteslu/agentgate` / agentgate.org: HITL yazma onayı ve MCP sunucusu.
  [listeleme](https://openclawlaunch.com/skills/agentgate)
- [`iamdainwi/AgentGate`](https://github.com/iamdainwi/AgentGate): MCP policy, rate limit,
  redaction ve audit. Neredeyse aynı fikir.
- amitpaz1 AgentGate ve agentkitai AgentGate (HITL onay kütüphaneleri), agentgatelabs.com.
- Ayrıca Linux Foundation'ın **agentgateway** projesinin adı çok yakın.

"AgentGate4J" Maven Central'da yok, ama arama sonuçlarında ve markada karışıklık riski yüksek.
Faz 0'da yeni bir isim seçilecek. Adaylar: VetoMCP, QuorumGate, LedgerGate.

## 5. MCP spesifikasyonu

Güncel kararlı sürüm **2026-07-28**.
[changelog](https://modelcontextprotocol.io/specification/2026-07-28/changelog),
[blog](https://blog.modelcontextprotocol.io/posts/2026-07-28/)

- `initialize` el sıkışması ve `Mcp-Session-Id` başlığı **kaldırıldı**. Yerine
  `server/discover` geldi. Her istek kendi sürüm ve yetenek bilgisini `_meta` içinde taşıyor.
- **Tasks** ana spesifikasyondan çıkıp extension oldu (`io.modelcontextprotocol/tasks`).
  Tasks'ın kendi principal-binding kuralları var (doğrulanmadı).
- **Sampling, Roots ve Logging deprecated.** En erken kaldırılma tarihi ~Temmuz 2027.
- Elicitation (form ve URL modu) çok turlu istek modeline (MRTR, `input_required`)
  geçti (doğrulanmadı).
- Tool annotation'ları (`destructiveHint`, `readOnlyHint`, ...) yalnızca ipucu.
  Güvenilmeyen sunucudan gelenlere dayanılmamalı.

Gateway'e etkileri:

1. **Oturum kavramını gateway kendisi tanımlamalı**, çünkü protokolde artık oturum yok.
   Oturum = JWT'deki ajan/kullanıcı kimliği + korelasyon ID. "Oturum başına limit"
   bu tanıma göre uygulanır.
2. **Onay beklerken bağlantı:** Saatlerce açık HTTP bağlantısı yanlış, çünkü
   load balancer zaman aşımına düşer ve stateless modelle çelişir.
   - Birincil yol: çağrı PENDING olarak kaydedilir, istemciye Tasks handle'ı ya da
     `input_required` / onay linki döner.
   - Yedek yol (eski istemci): en fazla ~60 sn senkron beklenir, süre dolunca EXPIRED
     (fail-closed).
3. Sampling proxy kapsam dışı.

## 6. Java yığını

- **Java 25 LTS**: Eylül 2025'ten beri GA.
- **Spring Boot 4.0**: OSS desteği **31 Aralık 2026**'da bitiyor.
  [HeroDevs](https://www.herodevs.com/blog-posts/spring-boot-4-0-end-of-life)
  → **4.2** ile başlanmalı. 4.2'nin çıkış tarihi (Kasım 2026) tek kaynağa dayanıyor
  (doğrulanmadı), Faz 0'da spring.io'dan kontrol edilecek.
- **Spring AI 2.0 GA** (Haziran 2026) Boot 4 ve MCP Java SDK 2.0 ile geliyor.
  [blog](https://spring.io/blog/2026/06/12/spring-ai-2-0-0-GA-available-now/)
  Spring'e özgü MCP transport'ları SDK'dan çıkarılıp Spring AI'ye taşındı.
- **Spring AI 2.1**: 2026-07-28 spesifikasyonu için MCP Java SDK 2.2+ gerekiyor.
  [MCP belgesi](https://docs.spring.io/spring-ai/reference/2.1/api/mcp/mcp-overview.html)
- **Spring AI 2.1 Tool Call Confirmation** (`ToolCallConfirmationPolicy`,
  `requiresConfirmation`) ile insan onayı geldi.
  [belge](https://docs.spring.io/spring-ai/reference/2.1/api/tools/tool-call-confirmation.html),
  [2.1.0-RC1](https://spring.io/blog/2026/10/23/spring-ai-2-1-0-RC1-available-now/)
  **Ama bu onay ajanın kendi uygulamasının içinde çalışır.** Ajan ele geçirilirse
  ya da Spring AI dışında bir ajan kullanılırsa (Claude Desktop, Cursor, Python ajanı)
  koruma ortadan kalkar. Gateway ise ajanın dışında zorlar. README'nin ana mesajı bu fark
  olmalı. Spring AI'nin policy arayüzü tasarım örneği olarak alınabilir.
- Spring AI'nin hazır bir çoklu sunucu MCP gateway'i yok.

## 7. Ayırt ediciler

1. **Görevler ayrılığı ve kalıcı async onay**: Postgres'te tutulan durum makinesi, fail-closed
   süre sonu, 2026-07-28 uyumlu bekleme.
2. **Doğrulanabilir audit**: SHA-256 zinciri. Policy sürümü ve onaylayan kişi de kayda girer.
   Zincir bağımsız bir `verify` endpoint'i ya da CLI ile doğrulanır.
3. **Runtime schema pinning**: upstream aracın şema ya da açıklama hash'i değişirse çağrı
   bloklanır veya HIGH onaya düşer (rug-pull koruması).
4. **Spring-native**: hem bağımsız gateway hem gömülebilir Spring Boot starter.

## 8. Orijinal fikre göre kapsam değişiklikleri

Kesilenler:
- Sampling proxy (deprecated).
- LLM token yönlendirme ve maliyet takibi (Portkey'in alanı).
- Terraform + AWS `apply`: para harcar. Yalnız `terraform validate` kalır.
- MVP'de Slack ve e-posta. Yerine webhook ve yerel Mailpit.
- MVP'de policy editör UI. YAML/GitOps yeterli.

Eklenenler:
- Schema pinning.
- SSRF / URL allowlist.
- Yerel `docker compose` demo.

Hafta tahminleri kaldırıldı. Fazlar bağımlılık sırasıyla ilerliyor:
[YOL-HARITASI.md](YOL-HARITASI.md).

## 9. Doğrulanmamış veya çelişen iddialar

- Envoy AI Gateway'in "Agent Router" adını alması (yalnız Gemini söylüyor).
- Spring Boot 4.2'nin çıkış tarihi (tek kaynak).
- Docker MCP Gateway'de `@requireApproval` ve Cedar desteği (yalnız Gemini).
- Rakiplerin yıldız sayıları (Gemini tahmini, değişken).
- 2026-07-28 sürümünde ping kaldırıldı mı: kaynaklar çelişiyor.
