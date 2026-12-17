# AgentGate4J — fazlı yol haritası

Durum: 17 Aralık 2026, kod yok. Arka plan ve kaynaklar için: [ARASTIRMA.md](ARASTIRMA.md).

## Kurallar

- Süre ve hafta tahmini yok. Fazlar bağımlılık sırasıyla ilerler.
- Bir faz, "Bitti" kriteri **otomatik bir testle** kanıtlanmadan kapanmaz.
- Güvenlik varsayılanı **deny-by-default** ve **fail-closed**.
- Para harcayan hiçbir şey yok: ücretli LLM API'si veya bulut `apply` kullanılmaz.
  Demo ajanı sahte (scripted) çalışır.
- MCP spesifikasyonu **2026-07-28** sürümüne sabitlenir (ADR-001).

## Hedef yığın (Faz 0'da doğrulanacak)

| Katman | Seçim |
|---|---|
| Dil | Java 25 LTS, virtual threads |
| Çatı | Spring Boot 4.2, Spring Security (JWT) |
| MCP | Spring AI 2.1 + MCP Java SDK 2.2+ |
| Veri | PostgreSQL (onay, policy sürümü, audit), Redis (sayaçlar) |
| UI | Angular (onay kutusu, audit doğrulama) |
| Test | JUnit 5, Testcontainers, ArchUnit |
| Dağıtım | Docker Compose. Terraform yalnız `validate` |

## Mimari akış

```
Ajan ──MCP──▶ Gateway ──MCP──▶ Upstream MCP sunucuları
               │
               ├ 1 Kimlik (JWT: ajan + kullanıcı)
               ├ 2 Schema pin kontrolü
               ├ 3 Policy → ALLOW / DENY / risk
               ├ 4 HIGH → onay (PENDING)
               ├ 5 Bütçe / döngü kesici
               ├ 6 İlet, sonucu al
               └ 7 Audit zincirine yaz
```

---

## Faz 0 — Doğrulama ve temel kararlar ✅ (17 Aralık 2026)

Sonuç: isim **Vetogate**, sürümler sabitlendi, ADR-001..004 yazıldı, spike 3/3 test geçti.
Ayrıntı: [faz0/](faz0/), [adr/](adr/). Spike'tan Faz 1'e kalanlar:
[spike-sonucu.md](faz0/spike-sonucu.md#bilinen-eksikler-ve-faz-1e-kalanlar).

Yapılacaklar:
- **İsim seç** (adaylar: VetoMCP, QuorumGate, LedgerGate). GitHub, Maven Central,
  npm ve alan adında boş olduğunu kontrol et.
- Sürümleri sabitle: Boot 4.2, Spring AI 2.1, MCP SDK. Kontrol için Context7 ve
  spring.io kullanılır.
- **Spike:** Spring AI MCP client + server ile tek bir aracı ileten minimal proxy
  (Streamable HTTP + stdio upstream).
- ADR'ler:
  - ADR-001: MCP spesifikasyon sürümü ve geriye uyumluluk politikası.
  - ADR-002: Onay beklerken bağlantı stratejisi (Tasks / `input_required` / kısa senkron).
  - ADR-003: Oturum tanımı (protokolde oturum kalmadı).
  - ADR-004: Neden Postgres + Redis.
  - ADR-005: Bütçe sayaçları ve döngü kesici (Faz 4).
  - ADR-006: Hash-chained audit log (Phase 5).

**Bitti:**
- Spike tek bir `tools/call` isteğini uçtan uca iletiyor ve bunu bir test kanıtlıyor.
- 4 ADR yazılmış.
- İsim kesinleşmiş.

## Faz 1 — Şeffaf proxy çekirdeği ✅ (17 Aralık 2026)

Sonuç: iki upstream (HTTP + stdio) tek katalogda, JWT kimliği, oturum ve korelasyon
kimliği çalışıyor. 23 test geçti; örnek ajan elle doğrulandı. Ayrıntı ve Faz 2'ye kalanlar:
[faz1/sonuc.md](faz1/sonuc.md).

Yapılacaklar:
- Çoklu upstream yapılandırması (YAML).
- Birleşik araç kataloğu. Araçlar `server.tool` biçiminde namespace alır, isim
  çakışması engellenir.
- `server/discover` ve `tools/list` birleştirme.
- İki sahte MCP sunucusu:
  - `fake-db`: `read_customer`, `delete_customer`
  - `fake-payments`: `get_balance`, `refund_payment`
- Ajan kimliği: JWT (Spring Security), `agent_id` ve `on_behalf_of` claim'leri.
- Korelasyon ID'si üretimi.

**Bitti:**
- Örnek ajan ya da MCP Inspector iki sunucunun araçlarını tek katalogda görüp çağırabiliyor.
- Kimliksiz istek 401 alıyor.

## Faz 2 — Policy motoru ve risk sınıflandırma ✅ (17 Aralık 2026)

Sonuç: YAML policy (deny-by-default, ilk eşleşen kazanır), risk seviyeleri, SSRF allowlist,
schema pinning. Kodu Gemini 4 Neon yazdı, Claude denetledi. 124 test geçti. Ayrıntı:
[faz2/sonuc.md](faz2/sonuc.md).

Yapılacaklar:
- YAML kurallar:
  - deny-by-default,
  - glob ile araç eşleme (`read_*`),
  - ajan ve kullanıcı bazlı izin,
  - parametre koşulları (`amount > 1000 → HIGH`).
- Risk seviyeleri:
  - LOW: geçir,
  - MEDIUM: logla ve geçir,
  - HIGH: onaya gönder.
- Tool annotation'ları yalnız ipucu olarak kullanılır. YAML her zaman üstündür.
- **Schema pinning:** ilk görülen araç şemasının ve açıklamasının hash'i saklanır.
  Hash değişirse araç bloklanır ya da HIGH'a düşer.
- SSRF / URL allowlist (URL alan parametreler için).
- Policy sürümlenir. Her karar, hangi policy sürümüyle verildiğini taşır.

**Bitti:**
- Tablo tabanlı testler: her kural için allow, deny ve risk sonucu doğrulanıyor.
- Şeması değişen araç testte bloklanıyor.

## Faz 3 — İnsan onayı (HITL) akışı — projenin kalbi ✅

**3a ✅ (17 Aralık 2026):** Postgres durum makinesi, `gateway.check_approval`, onay REST
API'si, webhook. Dört "bitti" kriterinin dördü de testle kanıtlı. Kodu Gemini 4 Neon yazdı.
Ayrıntı: [faz3/sonuc-3a.md](faz3/sonuc-3a.md).
**3b ✅ (18 Aralık 2026):** Angular 22 onay ekranı (gateway jar'ına gömülü, `/approvals/`),
CSP, görünmez karakter uyarısı, geliştirici girişi, demo ajanda uçtan uca onay senaryosu.
Ayrıntı: [faz3/sonuc-3b.md](faz3/sonuc-3b.md).

Yapılacaklar:
- Postgres'te durum makinesi:
  - Geçişler: `PENDING → APPROVED | REJECTED | EXPIRED`.
  - Geçersiz geçişler reddedilir.
  - Eşzamanlı onaylara karşı optimistic locking.
- **Görevler ayrılığı:** onaylayan kişi, isteği başlatan kullanıcıyla aynı olamaz.
- **Fail-closed süre sonu:** zamanlanmış iş PENDING kayıtları EXPIRED yapar.
  EXPIRED çağrı upstream'e asla gitmez.
- Idempotency key: aynı onay iki kez uygulanmaz.
- Bekleme stratejisi (ADR-002'ye göre):
  - Tasks extension handle'ı,
  - ya da `input_required` / onay linki,
  - eski istemci için en fazla ~60 sn senkron bekleme.
- Angular onay kutusu: bekleyen listesi, istek detayı ve parametreleri,
  onay/red ve gerekçe.
- Webhook bildirimi. Yerelde Mailpit ile e-posta denemesi yapılabilir.

**Bitti:**
- Gateway yeniden başlatıldıktan sonra bekleyen onay korunuyor ve onaylanabiliyor.
- Kullanıcının kendi isteğini onaylaması reddediliyor.
- Süresi dolan çağrı upstream'e hiç gitmiyor.
- Aynı onayın iki kez uygulanmadığı testle kanıtlı.

## Faz 4 — Bütçe, rate limit ve döngü kesici ✅

**18 Aralık 2026:** Redis'te tek Lua script'le atomik bütçe (oturum, ajan, kullanıcı) ve
döngü kesici, devre yönetim API'si, Redis kapalıyken ret. Üç "bitti" kriteri de testle
kanıtlı. Kararlar: [ADR-005](adr/ADR-005-butce-ve-dongu-kesici.md). Ayrıntı: [faz4/sonuc.md](faz4/sonuc.md).

Yapılacaklar:
- Redis sayaçları: oturum, ajan ve kullanıcı başına çağrı sayısı, toplam süre ve
  ajanın beyan ettiği token sayısı.
- **Döngü tespiti:** aynı araç ile kanonik parametre hash'i bir pencere içinde N kez
  görülürse devre açılır.
- Devre durumu, soğuma süresi ve elle sıfırlama.
- Redis'e erişilemezse varsayılan davranış fail-closed. Bu davranış yapılandırılabilir
  ve kararı ADR'de yazılır.

**Bitti:**
- Yük testi limitte kesiyor.
- Döngü senaryosu N'inci çağrıda durduruluyor.
- Redis kapalıyken çağrılar reddediliyor.

## Faz 5 — Hash zincirli audit ✅

**18 December 2026:** append-only `audit_events` chain (advisory-lock single writer, `VGA1`
length-prefixed hash), verify API, independent CLI verifier, checkpoints, Angular audit screen.
Both "done" criteria are proven by tests. Decisions: [ADR-006](adr/ADR-006-hash-chained-audit.md).
Details: [faz5/result.md](faz5/result.md).

Yapılacaklar:
- Her kayıt şunları içerir:
  - kim (ajan, kullanıcı),
  - ne (araç, parametre özeti),
  - karar,
  - policy sürümü,
  - onaylayan kişi,
  - sonuç,
  - zaman.
- Kanonik JSON + SHA-256. Her kayıt önceki kaydın hash'ini (`prev_hash`) taşır.
- Kayıtlar tek yazıcı ile sıralı eklenir (Postgres advisory lock), böylece
  eşzamanlı yazımda zincir dallanmaz.
- `GET /audit/verify` ve bağımsız bir CLI doğrulayıcı.
- Periyodik checkpoint: dışa aktarılabilir son hash.
- Angular'da audit arama ekranı ve "zinciri doğrula" butonu.

**Bitti:**
- Veritabanında elle değiştirilen bir kayıt verify'da tespit ediliyor ve kırılma noktası
  raporlanıyor.
- Eşzamanlı yük altında zincir sağlam kalıyor.

## Faz 6 — Demo, test ve belge

Yapılacaklar:
- Testcontainers entegrasyon testleri (Postgres + Redis + sahte upstream'ler).
- ArchUnit kuralları: katman sınırları, policy çekirdeği Spring'e bağımlı değil.
- **Demo senaryosu:**
  1. Prompt injection'a uğramış sahte ajan `refund_payment(amount=5000)` çağırır.
  2. Gateway çağrıyı HIGH olarak sınıflandırır ve PENDING'e alır.
  3. Onaycı ekranda çağrıyı reddeder.
  4. Audit zinciri doğrulanır.
- `docker compose up` ile tek komutta ayağa kalkan demo.
- README: "neden gateway, neden ajan içi onay yetmez" anlatımı, mimari diyagram,
  demo GIF.
- CI: GitHub Actions (build, test, `terraform validate`).

**Bitti:**
- Temiz bir makinede tek komutla demo çalışıyor.
- CI yeşil.

## Faz 7 — Yayın ve MVP sonrası

Yapılacaklar:
- GitHub release ve sürüm notları.
- Gömülebilir **Spring Boot starter** modülü.
- MVP sonrası, öncelik sırasıyla:
  1. Slack onayı
  2. PII maskeleme
  3. OPA adapter
  4. OpenTelemetry trace
  5. Helm chart
  6. Multi-tenant

**Kullanıcı onayı gerekenler:**
- HN, r/java ve r/SpringBoot duyuruları (dışarıya paylaşım).
- Maven Central'a yayın.

**Bitti:**
- Release yayınlandı.
- Starter ayrı bir örnek projede çalışıyor.

---

## Açık riskler

- MCP spesifikasyonu hâlâ değişiyor: Tasks ve elicitation detayları kayabilir.
  Bunlar adapter katmanının arkasında izole edilecek.
- Spring AI 2.1 ile gelen ajan içi onay, "gateway'e gerek var mı" sorusunu doğurur.
  README bu soruya açıkça cevap vermeli.
- İsim çakışması: Faz 0 tamamlanmadan repo açılmamalı.
