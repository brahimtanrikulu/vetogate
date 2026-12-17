# Faz 4 — Sonuç: bütçe, rate limit ve döngü kesici

Tarih: 18 Aralık 2026. Durum: **tamamlandı**.
Kodu Gemini 4 Neon yazdı; görev tanımı, derleme, test, inceleme, ADR ve belgeler Claude'da.
İlk çıktıda iki test hatası vardı. Biri ham HTTP ile yapılan MCP çağrısının 400 alması, öteki
test Postgres'inin bağlantı sınırının dolmasıydı. İkisi de geri bildirimle düzeltildi.
Kararlar: [ADR-005](../adr/ADR-005-butce-ve-dongu-kesici.md).

## "Bitti" kriterleri

| Kriter | Kanıt |
|---|---|
| Yük testi limitte kesiyor | `BudgetLoadTest`: ajan limiti 20, 50 eşzamanlı çağrı. Upstream'e tam 20 çağrı ulaşıyor, 30'u `budget_exceeded` alıyor |
| Döngü senaryosu N'inci çağrıda durduruluyor | `LoopBreakerTest`: eşik 5, 5'inci çağrı `loop_detected` alıyor. Devre açıkken aynı araç farklı parametreyle de reddediliyor; devre sıfırlanınca çağrı yeniden geçiyor |
| Redis kapalıyken çağrılar reddediliyor | `RedisDownTest`: `deny` modunda `budget_unavailable` dönüyor ve upstream'e hiç gidilmiyor. `allow` modunda çağrı geçiyor. Devre API'si 503 dönüyor |

`./mvnw clean verify`: 182 Java testi + 39 arayüz testi, 0 hata (Testcontainers ile Redis 8 ve Postgres 17).

Elle çalıştırılan demo (`dev` profili, compose ile Postgres + Redis):

```
6) Döngü senaryosu
   [1..4] db.read_customer {customerId=C-2} -> C-2: Demo Müşteri İki, segment: kurumsal
   [5] db.read_customer {customerId=C-2} -> Döngü tespit edildi; 'db.read_customer' aracı için devre açıldı. 60 saniye sonra tekrar deneyin.
7) Elle sıfırlama
   DELETE /api/circuits/5185…c329 -> HTTP 204
   Sıfırlama sonrası çağrı geçti: C-2: Demo Müşteri İki, segment: kurumsal
```

## Ne yapıldı

- **Bütçe sayaçları (Redis, tek Lua script).**
  - Oturum, ajan ve kullanıcı başına, sabit pencerede (varsayılan 1 saat) üç metrik
    sayılıyor: çağrı sayısı, toplam upstream süresi ve ajanın beyan ettiği token
    (`_meta["vetogate/tokens"]`).
  - Önce bütün limitler kontrol ediliyor, sonra sayaçlar artırılıyor. Ret alan çağrı bütçeyi tüketmiyor.
- **Döngü kesici.**
  - Aynı ajan + kullanıcı + araç + kanonik parametre özeti pencere içinde N kez görülürse
    devre açılıyor. Devre soğuma süresi boyunca o araç için her çağrıyı reddediyor.
  - Döngü anahtarına oturum katılmıyor; oturum değiştirerek atlatılamıyor.
- **Devre yönetimi.** `GET /api/circuits` ve `DELETE /api/circuits/{id}` (scope `vetogate:admin`).
  Geliştirici girişinde `"admin": true` ile bu scope'u taşıyan token alınabiliyor.
- **Fail-closed.**
  - Redis'e 500 ms içinde ulaşılamazsa çağrı reddediliyor.
  - `vetogate.budget.on-redis-failure=allow` ile çağrı geçer; bu durumda uyarı loglanıyor.
- **Sıra.**
  - Önce policy, sonra bütçe ve döngü kontrolü, sonra insan onayı.
  - Policy'nin reddettiği çağrı bütçeyi tüketmiyor.
  - `gateway.check_approval` bütçeden ve döngü kesiciden muaf.
- **Ortak kanonik özet.** Schema pinning ve döngü kesici aynı kanonik JSON + SHA-256
  yardımcısını (`common/CanonicalHash`) kullanıyor.

## Bilinen eksikler

- **Sabit pencere.** Pencere sınırında kısa sürede limitin iki katına kadar çağrı geçebilir. Kayan pencere sonraki bir iyileştirme.
- **Token beyanı doğrulanamaz.** Dürüst ajanın maliyetini sınırlar, saldırgana karşı koruma değildir.
- **Redis Cluster desteklenmiyor.** Script tek düğüm ya da Sentinel varsayıyor; Cluster için hash etiketi gerekir.
- **Ajan ya da kullanıcı bazında farklı limit yok.** Herkes aynı limitleri alıyor; kişiye özel limit policy dosyasına taşınabilir.
- **Devre ekranı yok.** Devreler yalnız REST API'den yönetiliyor; onay ekranına sekme olarak eklenebilir.
- **Ret kararları henüz kalıcı kayda yazılmıyor.** Audit zinciri Faz 5'te.
