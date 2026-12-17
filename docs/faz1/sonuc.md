# Faz 1 — Sonuç

Tarih: 17 Aralık 2026. Durum: **tamamlandı.**

## "Bitti" kriterleri

| Kriter | Kanıt |
|---|---|
| Örnek ajan iki sunucunun araçlarını tek katalogda görüp çağırıyor | `GatewayFederationTest.Catalog`, `.Calls`; `vetogate-demo-agent` elle çalıştırıldı |
| Kimliksiz istek 401 alıyor | `GatewayFederationTest.Identity.requestWithoutTokenIsRejected` |

`./mvnw test`: 23 test, 0 hata (JDK 25.0.5).

## Ne yapıldı

- **Çoklu upstream.** Her upstream ya `url` (Streamable HTTP) ya da `command` + `args`
  (stdio) ile tanımlanır. Upstream adı katalog namespace'idir, nokta içeremez; bu yüzden
  iki upstream'in araçları çakışmaz. Yanlış yapılandırmada gateway başlamaz.
- **Birleşik katalog.** `payments.get_balance`, `db.read_customer` gibi. Upstream
  listeleri 30 sn önbellekte tutulur (`vetogate.catalog.ttl`). MCP araç adı kuralına
  uymayan ya da tekrar eden araç katalogdan çıkarılır. Ulaşılamayan upstream katalogdan
  geçici olarak düşer, diğerleri çalışır.
- **`server/discover`.** Spring AI'nin modern sunucusu üretiyor; testle doğrulandı.
- **Ajan kimliği (ADR-003).** Spring Security resource server. JWT'de ajan claim'i
  (varsayılan `sub`) zorunlu; `on_behalf_of` isteğe bağlı. İmza, süre ve `aud` doğrulanır.
  Claim adları `vetogate.security.claims.*` ile değiştirilebilir.
- **Oturum.** JWT `sid` claim'i, yoksa `X-Gateway-Session` başlığı, o da yoksa yeni UUID.
  Kullanılan değer yanıtta döner. Biçimi bozuk oturum kimliği 400 alır.
- **Korelasyon kimliği.** Her HTTP isteği için gateway üretir; istemciden gelen değere
  güvenmez. Yanıtta, loglarda (`correlation_id`) ve HTTP upstream isteğinde
  `X-Correlation-Id` olarak bulunur.
- **Kimliğin çağrı yoluna taşınması.** HTTP isteği → `CallerContext` → MCP
  `McpTransportContext` → `GatewayToolRepository` → `ScopedValue` → upstream istemcisi.
  Kimliği olmayan MCP isteği katalog ve çağrı yolunda reddedilir (fail-closed).
- **Zorunlu ayarlar.** `request-state-secret` (en az 32 bayt) ve bir JWT doğrulayıcı
  olmadan gateway başlamaz. Faz 0'daki "her süreçte rastgele anahtar" uyarısı kapandı.
- **Upstream hatası.** Bağlantı ya da zaman aşımı hatası ajana `isError` sonucu olarak
  döner ve iç ayrıntı sızmaz. Upstream'in kendi protokol hatası olduğu gibi iletilir.
- **Yeni modüller.** `vetogate-fake-db` (HTTP ya da stdio) ve `vetogate-demo-agent`.

## Bulgular

- **Spring AI 2.1'in modern stdio sunucusu JVM'i ayakta tutmuyor.** Okuyucu thread'i
  daemon; `main` bitince süreç kapanıyor ve ilk istek yanıtsız kalıyor. Sahte sunucuda
  `spring.main.keep-alive=true` kullanıldı. Kapanış için süreç, onu başlatan süreci
  izliyor; gateway zorla öldürüldüğünde bile öksüz süreç kalmadığı doğrulandı.
- **stdio sunucusunda stdout yalnız JSON-RPC içindir.** Logback'e boş pattern verilince
  hata satırını stdout'a yazıyor ve akış bozuluyor. Doğrusu:
  `logging.threshold.console=off`.
- **MCP SDK sürümü Spring AI BOM'unda yönetilmiyor**, transitive geliyor. Parent POM'a
  `mcp-sdk.version=2.2.0` eklendi (Spring AI 2.1.0 ile aynı).
- **Bu makinede PATH'teki `java` 17.** `dev` profilindeki stdio komutu bu yüzden
  `${java.home}/bin/java` kullanıyor.

## Bilinen eksikler ve sonraki fazlara kalanlar

- **Katalog herkese aynı.** Ajana göre araç filtreleme yok; Faz 2'deki policy ile gelecek.
- **Upstream'e kimlik gitmiyor.** Ajanın token'ı bilerek iletilmiyor. Upstream
  yetkilendirmesi için token exchange (RFC 8693) ya da upstream başına servis kimliği
  sonraki bir fazda.
- **MCP yetkilendirme keşfi yok.** 401 yanıtı `WWW-Authenticate: Bearer` döner ama
  `resource_metadata` (RFC 9728, Protected Resource Metadata) yok. Claude Desktop gibi
  istemcilerin otomatik OAuth akışı için gerekli.
- **Oturum taşımayan ajan her istekte yeni oturum alır.** ADR-003'te öngörüldüğü gibi;
  bu yüzden Faz 4'te ajan ve kullanıcı limitleri ayrıca uygulanacak.
- **Liste değişikliği bildirimi yok.** Upstream araç listesi değişirse gateway bunu en geç
  TTL sonunda görür. Schema pinning (Faz 2) bu önbelleğin üstüne kurulacak.
- **Yalnız modern protokol.** Eski protokol (2025-11-25) uçları ADR-001'e göre sonraya.
- **MCP Inspector denenmedi.** Kanıt olarak kendi örnek ajanımız ve testler kullanıldı.
- **İstek gövdesi sınırı** Spring AI varsayılanı (16 MB). Faz 2'de daha dar bir sınır
  düşünülmeli.
