# Faz 3b — Sonuç: onay ekranı (Angular)

Tarih: 18 Aralık 2026. Durum: **tamamlandı**. Bu bölümle Faz 3 kapandı.
Kodu Gemini 4 Neon yazdı; görev tanımı, derleme, test, inceleme ve belgeler Claude'da.
Gemini'nin ilk çıktısında iki eksik vardı, ikisi de geri bildirimle düzeltildi:
- Görünmez Unicode "tag" karakterleri (U+E0000–E007F) ve birkaç başka görünmez karakter ekranda gizli kalıyordu.
- Demo ajan 20 saniyelik MCP istemci zaman aşımına takılıyordu; gateway ise onay için 30 saniye bekletiyor.

<p>
<img src="img/onay-listesi.png" alt="Onay listesi (masaüstü)" width="560">
<img src="img/gorevler-ayriligi.png" alt="Kendi isteğini onaylama reddi (telefon)" width="200">
<img src="img/onaylandi.png" alt="Onaylanan istek (telefon)" width="200">
</p>

## Kanıt

| Ne | Nasıl doğrulandı |
|---|---|
| Ekran gateway'den `/approvals/` altında sunuluyor, token istemiyor; veri yalnız token'la geliyor | `UiSecurityTest` (8 test) |
| MCP (`/mcp`) ve onay API'si hâlâ korumalı; `/approvals/` altına POST reddediliyor | `UiSecurityTest` |
| CSP `script-src 'self'`, `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer` | `UiSecurityTest`; tarayıcı konsolunda 0 CSP ihlali |
| Geliştirici girişi yalnız `dev-login=true` ve dev anahtarı varken açık | `DevLoginTest` (8), `ConfigValidationTest` |
| Parametredeki HTML çalışmıyor, düz metin görünüyor | `approval-detail.spec.ts` (`<img onerror>` DOM'a girmiyor) |
| Görünmez ve yön değiştiren karakterler görünür yapılıyor, uyarı çıkıyor | `reveal-invisible.spec.ts` |
| Token yalnız aynı origin'deki `/api/` isteklerine ekleniyor | `auth.interceptor.spec.ts` |
| `returnUrl` ile dış siteye yönlendirme yapılamıyor | `auth.service.spec.ts`, `login.spec.ts` |

`./mvnw clean verify`: 162 Java testi + 39 arayüz testi (Vitest), 0 hata.

**Elle uçtan uca deneme** (playwright-cli, telefon boyutu):
1. Demo ajan 1500'lük iade istedi. Gateway isteği bekletti ve onay linkini verdi.
2. Link giriş sayfasına yönlendirdi; girişten sonra doğrudan istek açıldı.
3. `ayse` olarak "Onayla" → *"Kendi isteğinizi onaylayamazsınız"*.
4. `mehmet` olarak gerekçeyle onaylandı.
5. Ajan `check_approval` ile sonucu aldı: `İade yapıldı: ACC-1 1500.0`.

## Ne yapıldı

- **`vetogate-ui` modülü (Angular 22).**
  - Teknik: standalone bileşenler, zoneless, signals, Vitest.
  - Maven `frontend-maven-plugin` Node'u `target/` içine kurar, derler ve test eder.
  - Çıktı jar içinde `META-INF/resources/approvals/` altına konur. Gateway bu jar'a bağımlı; ayrı web sunucusu yok.
- **Sayfalar:**
  - Giriş.
  - Liste: segment filtresi, 5 sn'de bir yenileme (sekme görünmezken durur), kalan süre sayacı.
  - Detay: istek, politika, parametreler, karar ve yürütme bilgisi. Onayda gerekçe isteğe bağlı, retde zorunlu. Hatalar ProblemDetail'den Türkçe gösterilir: 403 görevler ayrılığı, 409 çakışma, 404.
- **Görünüm:**
  - Apple HIG + Liquid Glass kalıbı: cam yüzeyler, sistem renkleri, açık ve koyu tema.
  - Telefon öncelikli: dokunma hedefleri en az 44 px.
  - Harici font ya da CDN yok.
- **Güvenlik:**
  - Ajanın gönderdiği parametreler saldırgan kontrolünde sayılır: yalnız metin olarak gösterilir, `innerHTML` yok.
  - Görünmez karakterler `‮` / `\u{E0069}` gibi görünür yazılır. Örnekler: bidi, sıfır genişlik, Unicode tag, varyasyon seçici.
  - Token `sessionStorage`'da durur (sekme kapanınca silinir). 401 gelince çıkış yapılır.
- **Gateway:**
  - `/approvals/**` için ayrı güvenlik zinciri: yalnız GET/HEAD, CSP başlıkları.
  - SPA yönlendirmesi: yalnız `/`, `/login` ve UUID biçimindeki yollar.
  - `GET /api/ui/config` uç noktası.
  - Geliştirici girişi `POST /api/dev/token`: 1 saatlik, `vetogate:approve` scope'lu HS256 token verir.
- **Demo ajan:**
  - 5. adım eklendi: iade isteği, onay linki, ardından `check_approval` ile sonucu bekleme (en çok 5 dk).
  - İstemci zaman aşımı 90 sn'ye çıkarıldı.

## Bilinen eksikler

- **Üretim girişi yok.**
  - Ekran şimdilik token yapıştırarak ya da (yalnız dev'de) geliştirici girişiyle açılıyor.
  - OIDC (authorization code + PKCE) ile kimlik sağlayıcı girişi sonraki fazlarda.
- **`style-src 'unsafe-inline'`.**
  - Angular bileşen stillerini `<style>` etiketiyle eklediği için gerekiyor.
  - Script tarafında satır içi kod yok (`script-src 'self'`).
  - Nonce'lu CSP sonraki bir iyileştirme.
- **Paketlenmiş gateway jar'ı Docker Compose'u kendisi başlatmıyor.** Spring Boot, `spring-boot-docker-compose` bağımlılığını fat jar'a koymaz. Jar'la çalıştırırken Postgres adresi `VETOGATE_DB_*` ile verilmeli; `spring-boot:run` ile sorun yok.
- **Çok büyük tam sayılar.** JavaScript sayı sınırını (2^53) aşan parametre değerleri yuvarlanabilir. Tutar alanlarında bu sınıra yaklaşılmaz, yine de not edildi.
- **Gerçek zamanlı bildirim yok.** Ekran 5 saniyede bir yenileniyor; SSE/WebSocket yok.
- **Build süresi.** İlk build Node'u indirir. Her `mvnw verify` Angular'ı derleyip test eder, bu da yaklaşık 1,5 dk ekler.
