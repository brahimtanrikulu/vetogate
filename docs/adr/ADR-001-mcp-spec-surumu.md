# ADR-001: MCP spesifikasyon sürümü

Durum: Kabul edildi, 17 Aralık 2026.

## Bağlam

MCP 2026-07-28 sürümü protokolü baştan tasarladı:
- stateless, `initialize` el sıkışması yok, oturum yok,
- `server/discover` geldi,
- sunucudan istemciye girdi istekleri MRTR ile yapılıyor,
- Sampling, Roots ve Logging deprecated.

Ancak piyasadaki ajanların bir kısmı hâlâ 2025-11-25 (eski) protokolünü konuşuyor.
Spring AI 2.1 ve MCP Java SDK 2.2 iki protokolü de destekliyor.

## Karar

- **Ajana bakan taraf** (gateway'in sunucu yüzü): birincil protokol
  **2026-07-28 (`MODERN`)**.
  - Eski protokol (Streamable HTTP, 2025-11-25) için ikinci bir uç sunmak Faz 0
    spike'ında denenecek.
  - Tek uygulamada iki protokol mümkün değilse eski protokol desteği Faz 7'ye kalır.
- **Upstream tarafı** (gateway'in istemci yüzü): her upstream bağlantısı için protokol
  ayrı seçilir (`protocol: MODERN` ya da eski). Bunu Spring AI zaten destekliyor.
- Deprecated özellikler (Sampling, Roots, Logging) proxy'lenmez.
- Spesifikasyon tipleri bir adapter katmanının arkasında tutulur. Policy, onay ve audit
  çekirdeği MCP SDK tiplerine bağımlı olmaz (Faz 6'da ArchUnit ile zorlanır).

## Sonuçlar

- Spesifikasyon değişirse yalnız adapter katmanı etkilenir.
- Eski istemciler ilk sürümde desteklenmeyebilir. Bu README'de açıkça yazılır.
