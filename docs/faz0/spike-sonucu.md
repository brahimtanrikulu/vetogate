# Faz 0 — Spike sonucu

Tarih: 17 Aralık 2026. Durum: **başarılı.**

## Ne kanıtlandı

Ajan (modern MCP istemcisi), gateway'e (MCP 2026-07-28 sunucusu) bağlanıyor. Gateway
çağrıyı sahte ödeme sunucusuna (MCP 2026-07-28) iletiyor. Zincir gerçek HTTP üzerinde
uçtan uca çalışıyor.

`ProxySpikeTest` (3/3 geçti):
- `agentSeesUpstreamToolsUnderNamespace`: katalogda `payments.get_balance` ve
  `payments.refund_payment` görünüyor.
- `toolCallIsForwardedEndToEnd`: `payments.get_balance(ACC-1)` upstream'den gerçek
  sonucu döndürüyor.
- `unknownToolIsNotForwarded`: katalogda olmayan araç upstream'e gitmiyor.

Çalıştırmak için (JDK 25):
`./mvnw test` (PowerShell'de `.\mvnw.cmd test`)

## Mimari bulgu (Faz 1'in temeli)

- Spring AI 2.1'in modern sunucusu araçları bir `McpSyncToolRepository` üzerinden alıyor.
  Varsayılan bellek içi depo `@ConditionalOnMissingBean` ile tanımlı.
- Gateway kendi deposunu ([GatewayToolRepository](../../vetogate-gateway/src/main/java/dev/vetogate/gateway/catalog/GatewayToolRepository.java))
  bean olarak veriyor:
  - `list(ctx, cursor)`: her çağırana özel katalog üretir (`McpRequestContext` kimlik
    bilgisini taşır).
  - `find(ctx, name)` ve handler: tüm çağrıların geçtiği **tek nokta**. Policy, onay,
    bütçe ve audit adımları buraya bağlanacak.
- Upstream çağrısı `callOnce()` ile yapılıyor ve sonuç `CallToolOutcome` olarak dönüyor.
  `inputResponses` ve `requestState` de iletiliyor, yani upstream'in çok turlu (MRTR)
  istekleri gateway'den geçebiliyor.
- Spring AI belgelerinin uyarısı: modern bağlantıların araçlarını
  `expose-mcp-client-tools=true` ile yeniden yayınlama. Araçlar her istekte çağıran adına
  çözülmeli. Gateway tam olarak bunu yapıyor.

## Bilinen eksikler ve Faz 1'e kalanlar

- Upstream istemcileri paylaşımlı ve kimliksiz. Çağıranın kimliği
  `transportContextProvider` ile taşınmalı (ADR-003).
- `find` her çağrıda upstream'den araç listesini yeniden çekiyor. Önbellek ve TTL
  gerekiyor. Bu önbellek schema pinning için de temel olacak.
- **`HmacRequestStateCodec` anahtarı her süreç için rastgele üretiliyor.** Yeniden
  başlatmada ve çok örnekli çalışmada MRTR durumu bozulur.
  `spring.ai.mcp.server.modern.request-state-secret` ortam değişkeninden verilmeli.
- Yalnız modern protokol denendi. Eski protokol (2025-11-25) için ikinci uç
  ADR-001'e göre sonraya bırakıldı.
- STDIO upstream denenmedi (Faz 1).
- MCP SDK sürümü Spring AI BOM'undan geliyor: **2.2.0** (2.2.1 değil). BOM'a uyuldu.
