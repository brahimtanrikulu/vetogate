# Faz 3a — Sonuç: insan onayı durum makinesi

Tarih: 17 Aralık 2026. Durum: **tamamlandı** (onay ekranı 3b'de).
Kodu Gemini 4 Neon yazdı; görev tanımı, derleme, test, inceleme ve belgeler Claude'da.
Gemini'nin ilk çıktısında tek test hatası vardı (yeniden başlatma testinde property önceliği),
geri bildirimle düzeltildi.

## "Bitti" kriterleri

| Kriter | Kanıt |
|---|---|
| Gateway yeniden başlatıldıktan sonra bekleyen onay korunuyor ve onaylanabiliyor | `ApprovalRestartTest`: bağlam A'da PENDING, A kapanır, B'de onay + yürütme, bakiye bir kez artar |
| Kullanıcının kendi isteğini onaylaması reddediliyor | `ApprovalFlowTest.separationOfDuties…`: `ayse` ve ajanın kendisi 403, `mehmet` 200 |
| Süresi dolan çağrı upstream'e hiç gitmiyor | `…expiredApprovalCannotBeApprovedOrExecuted`: onay 409, `check_approval` ret, hesap hiç açılmamış |
| Aynı onay iki kez uygulanmıyor | `…concurrentAndRepeatedCheckApprovalExecutesUpstreamOnlyOnce`: 5 eşzamanlı + 1 tekrar, tek iade kimliği, bakiye bir kez |

`./mvnw clean verify`: 145 test, 0 hata (Docker 29.10.2, Testcontainers 2.0.5, Postgres 17).
`dev` profiliyle elle doğrulandı: gateway Postgres'i `compose.yaml` ile başlattı, Flyway şemayı kurdu.

## Ne yapıldı

- **Durum makinesi (Postgres, Flyway `V1__approvals.sql`).** `PENDING → APPROVED | REJECTED |
  EXPIRED`. Her geçiş tek koşullu `UPDATE` (durum + `version` + süre); 0 satır = geçiş reddi.
  Böylece eşzamanlı iki onaycıdan yalnız biri kazanır.
- **Gateway akışı (ADR-002).** HIGH risk → PENDING kayıt → en fazla `sync-wait` (30 sn,
  üst sınır 60) bekleme → karar yoksa ajana `approval_id`, durum ve onay linki
  (`structuredContent` ile de). Ajan `gateway.check_approval` ile sorar.
- **Tek yürütme.** `APPROVED + NOT_STARTED → RUNNING` koşullu geçişini kazanan çağrı upstream'e
  gider; sonuç saklanır ve sonraki sorgular saklı sonucu alır. Yürütme kayıttaki argümanlarla
  yapılır, ajan argümanları onaydan sonra değiştiremez.
- **Görevler ayrılığı.** Onaycı (`sub`), isteği yapan ajan ya da adına çalışılan kullanıcı
  olamaz. Onay API'si `vetogate:approve` scope'u ister.
- **Süre sonu.** Zamanlanmış iş süresi geçen PENDING'leri EXPIRED yapar; ayrıca her onay ve
  yürütme süreyi kendisi de kontrol eder (iş gecikse bile fail-closed).
- **Gizlilik.** Başka ajanın onayı "bulunamadı" döner. Webhook argümanları göndermez;
  `webhook-secret` varsa HMAC-SHA256 imzası (`X-Vetogate-Signature`).
- **Tasks extension yok.** MCP Java SDK 2.2'de destek bulunmadığı için yalnız
  `check_approval` yolu uygulandı (ADR-002 madde 4'ün yedeği).

## Bilinen eksikler

- **Onay ekranı yok** (Faz 3b, Angular). Şimdilik REST API ile onay veriliyor.
- **`RUNNING`'de kalan kayıt** (yürütme sırasında süreç çökerse) otomatik yeniden
  yürütülmez; çift ödeme riskini önlemek için bilinçli. Yönetici müdahalesi gerekir.
- **Onay ve yürütme için tek süre** (`ttl`, 15 dk). Geç onaylanan çağrının yürütme penceresi kısa kalabilir.
- **Argümanlar veritabanında düz JSON.** Hassas alan maskeleme Faz 7'de (PII maskeleme).
- **Pin kayıtları hâlâ bellekte**; Postgres'e taşınması sonraki adım.
- **Docker Desktop** bu makineye kuruldu (17.12.2026); testler için çalışır durumda olmalı.
