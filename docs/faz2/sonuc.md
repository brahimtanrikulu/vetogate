# Faz 2 — Sonuç

Tarih: 17 Aralık 2026. Durum: **tamamlandı.**
Kodu Gemini 4 Neon (`agy`, `gemini-4-neon-high`) yazdı; görev tanımı, derleme, test,
inceleme ve belgeler Claude'da. Gemini'nin ilk çıktısında tek derleme hatası vardı
(record constructor erişimi), geri bildirimle düzeltildi.

## "Bitti" kriterleri

| Kriter | Kanıt |
|---|---|
| Tablo tabanlı testler: her kural için allow, deny ve risk | `PolicyEngineTest` (60 satır), `PolicyLoaderTest` (28) |
| Şeması değişen araç testte bloklanıyor | `RugPullTest`, `RugPullHighModeTest`, `ToolPinRegistryTest` |

`./mvnw clean verify`: 124 test, 0 hata. Demo ajan `dev` profiliyle elle doğrulandı.

## Ne yapıldı

- **YAML policy** (`vetogate.policy.location`). Kurallar sırayla değerlendirilir, ilk eşleşen
  karar verir; eşleşme yoksa ret (deny-by-default). Eşleşme: araç, ajan ve kullanıcı glob'ları
  + `when` koşulları (`eq ne gt gte lt lte in not_in matches url_host_in`).
- **Fail-closed koşullar.** Argüman yoksa, tipi uymuyorsa (ör. sayı yerine `"5000"`) ya da
  URL bozuksa çağrı reddedilir; sonraki kurala düşülmez.
- **Risk.** LOW geçer, MEDIUM loglanıp geçer, HIGH şimdilik reddedilir (insan onayı Faz 3).
  YAML'deki risk her zaman üstündür. Risk yazılmamışsa MEDIUM; aracın `destructiveHint`
  ipucu bunu HIGH'a çıkarabilir, `readOnlyHint` asla düşüremez.
- **Görünürlük.** Ajan yalnız izinli olabileceği araçları listede görür; gizli araç
  çağrılırsa "araç yok" gibi davranılır.
- **SSRF allowlist.** `url_host_in`: yalnız http/https, `user@host` reddedilir, `*.alan`
  alt alanları kapsar ama kök alanı ve sahte son eki (`sahtealt.izinli.org`) kapsamaz.
- **Schema pinning.** Aracın adı, açıklaması, şemaları ve annotation'larının kanonik JSON
  SHA-256'sı. Beklenen değer policy'deki `pins` ya da ilk görülen değer. Değişirse
  `on-pin-change: block` (varsayılan, araç kataloğdan düşer) ya da `high` (onaya düşer).
  Bir kez değişen araç, eski haline dönse de o süreç boyunca değişmiş sayılır.
- **Policy sürümü.** `version@sha256-ilk-12` (ör. `2026-12-17.1@9272e28b391f`); her karar
  ve log satırı bunu taşır.
- **Geçersiz policy** (bilinmeyen alan, tekrar eden id, bozuk regex, yanlış tip...) ya da
  policy konumu yoksa gateway başlamaz.

## Bilinen eksikler

- **İlk görülen pin bellekte.** Gateway yeniden başlarsa sıfırlanır; kalıcılık için `pins`
  policy'ye yazılmalı. Faz 3'te Postgres'e taşınacak, değişen pine yönetici onayı gelecek.
- **Policy sıcak yüklenmez**; değişiklik için yeniden başlatma gerekir.
- **Koşullar yalnız üst düzey argümanlara bakar** (`amount`), iç içe alanlara (`a.b`) değil.
- **HIGH risk şimdilik düz ret.** Faz 3'te PENDING onay kaydına dönüşecek.
