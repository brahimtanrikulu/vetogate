# 🛡️ Vetogate

**AI ajanları ile şirket sistemleri arasındaki güvenlik kapısı.**

Vetogate, AI ajanlarının [MCP](https://modelcontextprotocol.io) üzerinden yaptığı her araç
çağrısını arada durup kontrol eden bir gateway'dir. Java ve Spring Boot ile yazılıyor.
Riskli bir işlemi bir insan onaylamadan geçirmez, bütçeyi korur ve her şeyi
değiştirilemez bir şekilde kaydeder.

```mermaid
flowchart LR
    A["🤖 AI Ajanı<br/>Claude, Cursor,<br/>kendi ajanın"]
    V{{"🛡️ VETOGATE<br/>güvenlik kapısı"}}
    P["💳 Ödeme servisi"]
    D["🗄️ Veritabanı"]
    E["🏭 ERP / iç API"]
    H["👤 Onaycı<br/>insan"]

    A -- "araç çağrısı" --> V
    V -- "izin varsa" --> P
    V -- "izin varsa" --> D
    V -- "izin varsa" --> E
    V -. "riskliyse sorar" .-> H

    classDef agent fill:#E8F1FF,stroke:#0A84FF,stroke-width:2px,color:#0B2545
    classDef gate fill:#FFF4E5,stroke:#FF9F0A,stroke-width:3px,color:#3D2200
    classDef sys fill:#EAF8EE,stroke:#30D158,stroke-width:2px,color:#0B3D1B
    classDef human fill:#F3EDFF,stroke:#BF5AF2,stroke-width:2px,color:#2E1452
    class A agent
    class V gate
    class P,D,E sys
    class H human
```

> 📊 **Resimli anlatım:** [docs/MIMARI.md](docs/MIMARI.md): bir çağrının yolculuğu,
> demo senaryosu, onay akışı ve audit zinciri şemalarla anlatılıyor.

## Neden?

| Risk | Örnek | Vetogate'in cevabı |
|---|---|---|
| 🔓 Güvenlik | Prompt injection ile kandırılan ajan `refund_payment` çağırır | Politika + **insan onayı** |
| 💸 Maliyet | Döngüye giren ajan yüzlerce çağrı yapar | Bütçe + **döngü kesici** |
| 🕵️ Denetim | "Bunu hangi ajan, kimin adına yaptı, kim onayladı?" | **Hash zincirli** audit kaydı |

**Ajan içi onay yetmez mi?** Spring AI 2.1 gibi çatılar ajanın kendi kodu içinde onay
sorabiliyor. Ancak ajan ele geçirilirse ya da başka bir istemci (Claude Desktop,
Cursor, Python ajanı) kullanılırsa bu koruma ortadan kalkar. Vetogate ajanın
**dışında** durur, bu yüzden atlatılamaz.

## Özellikler

| | Özellik | Durum |
|---|---|---|
| 🔀 | Birden çok MCP sunucusunu tek katalogda toplama (`payments.get_balance`), HTTP ve stdio | ✅ Faz 1 |
| 🪪 | Ajan ve kullanıcı kimliği (JWT), oturum ve korelasyon kimliği; token'sız istek 401 | ✅ Faz 1 |
| 📏 | YAML politikalar, parametreye göre risk (`amount > 1000 → YÜKSEK`), SSRF allowlist | ✅ Faz 2 |
| 🧬 | Schema pinning: aracın tanımı sessizce değişirse durdurma | ✅ Faz 2 |
| 👤 | İnsan onayı: görevler ayrılığı, süre dolunca ret (fail-closed), restart'a dayanıklı | ✅ Faz 3 (API + ekran) |
| ⚡ | Bütçe ve hız limiti (oturum/ajan/kullanıcı), döngü kesici, Redis kapalıyken ret | ✅ Faz 4 |
| 📜 | Hash-chained audit log, `verify` API, independent CLI verifier, checkpoints, audit screen | ✅ Phase 5 |
| 🎬 | `docker compose up` ile tek komutta demo | Faz 6 |

Ayrıntılı plan: [docs/YOL-HARITASI.md](docs/YOL-HARITASI.md)

## Teknoloji

Java 25 · Spring Boot 4.2 · Spring AI 2.1 · MCP Java SDK 2.2 · MCP spec **2026-07-28**
· PostgreSQL · Redis · Angular · JUnit 5 · Testcontainers

## Hızlı başlangıç

Gereksinim: **JDK 25** ve **Docker** (testlerde ve yerelde Postgres için). Maven gerekmez,
projedeki wrapper kullanılır.

```bash
# Testler: ajan → Vetogate → iki sahte sunucu (HTTP + stdio), kimlik testleri dahil
./mvnw test            # Windows: .\mvnw.cmd test
```

> PATH'teki `java` başka sürümse `JAVA_HOME`'u JDK 25'e ayarlayın; wrapper onu kullanır.

Elle çalıştırma (bir kez `install`, sonra üç terminal):

```bash
# 0) Modülleri kur ve fake-db'nin çalıştırılabilir jar'ını üret (bir kez)
./mvnw install -DskipTests

# 1) Sahte ödeme MCP sunucusu (port 8081)
./mvnw -pl vetogate-fake-payments spring-boot:run

# 2) Vetogate, yerel geliştirme profiliyle (port 8080, uç nokta /mcp).
#    Postgres'i Docker'da (compose.yaml), sahte veritabanını alt süreç olarak başlatır.
./mvnw -pl vetogate-gateway spring-boot:run -Dspring-boot.run.profiles=dev

# 3) Örnek ajan: 401'i gösterir, kataloğu listeler, araç çağırır, sonra onaya düşen
#    bir iade ister ve onay gelene kadar bekler (en çok 5 dk), son olarak döngü
#    kesiciyi tetikler ve devreyi yönetim API'siyle sıfırlar
./mvnw -pl vetogate-demo-agent spring-boot:run

# 4) Ajanın yazdığı linki tarayıcıda açın: http://localhost:8080/approvals/<id>
#    "Geliştirici girişi"nde mehmet yazıp onaylayın. ayse kendi isteğini onaylayamaz.
```

Beklenen çıktı:

```
1) Token'sız istek
   HTTP 401 (beklenen: 401)
2) Kimlik: ajan=demo-agent, adına=ayse
3) Birleşik katalog
   - payments.get_balance: Bir hesabın bakiyesini döner.
   - payments.refund_payment: Bir ödemeyi iade eder ve iade kimliği döner.
   - db.read_customer: Bir müşteri kaydını okur.
   - gateway.check_approval: İnsan onayı bekleyen bir araç çağrısının durumunu sorgular. …
4) Çağrılar
   db.read_customer {customerId=C-1} -> C-1: Demo Müşteri Bir, segment: bireysel
   payments.get_balance {accountId=ACC-1} -> ACC-1 bakiye: 1500.00
5) İnsan onayı senaryosu
   Onaya düşecek iade deneniyor (≈30 sn bekleme)…
   Onay bekleniyor: http://localhost:8080/approvals/33e368f7-…
   Onaylandı, sonuç: İade yapıldı: ACC-1 1500.0 (refund 2ab70c91-…)
6) Döngü senaryosu
   [1..4] db.read_customer {customerId=C-2} -> C-2: Demo Müşteri İki, segment: kurumsal
   [5] db.read_customer {customerId=C-2} -> Döngü tespit edildi; … devre açıldı.
7) Elle sıfırlama
   DELETE /api/circuits/5185…c329 -> HTTP 204
   Sıfırlama sonrası çağrı geçti: C-2: Demo Müşteri İki, segment: kurumsal
```

`dev` profili herkese açık sabit anahtarlar kullanır, yalnız yerel geliştirme içindir.
Üretimde gateway şunlar olmadan başlamaz:

| Ayar | Ne için |
|---|---|
| `VETOGATE_REQUEST_STATE_SECRET` | Çok turlu MCP isteklerinin durumunu imzalar (en az 32 bayt) |
| `spring.security.oauth2.resourceserver.jwt.issuer-uri` (ya da `jwk-set-uri`) ve `audiences` | Ajan token'larını kimlik sağlayıcınızla doğrular |
| `VETOGATE_POLICY_LOCATION` | Policy dosyası, ör. `file:/etc/vetogate/policy.yml` |
| `VETOGATE_DB_URL`, `VETOGATE_DB_USER`, `VETOGATE_DB_PASSWORD` | Onay kayıtları için PostgreSQL |
| `vetogate.audit.checkpoint.file` (+ `.secret`) | Exports the audit chain head periodically (optionally HMAC-signed) so a rewritten chain is detected |
| `VETOGATE_REDIS_HOST`, `VETOGATE_REDIS_PORT` | Bütçe sayaçları ve döngü kesici. Ulaşılamazsa çağrılar reddedilir (`vetogate.budget.on-redis-failure`) |

Policy örneği (ilk eşleşen kural karar verir, eşleşme yoksa ret):

```yaml
version: "2026-12-17.1"
rules:
  - id: read-only
    tools: ["payments.get_balance", "db.read_*"]
    effect: allow
    risk: LOW                 # LOW: geçir · MEDIUM: logla ve geçir · HIGH: insan onayı
  - id: big-refund
    tools: ["payments.refund_payment"]
    when: [{arg: amount, op: gt, value: 1000}]
    effect: allow
    risk: HIGH
  - id: no-delete
    tools: ["db.delete_*"]
    effect: deny
```

`db.delete_customer` dev policy'de yasak olduğu için demo katalogda görünmez.

**İnsan onayı nasıl işler?** HIGH riskli çağrı (ör. 1000 üzeri iade) önce Postgres'e
`PENDING` yazılır; gateway kısa süre (varsayılan 30 sn) bekler. Karar gelmezse ajana
`approval_id` döner, ajan `gateway.check_approval` ile sorar. Onaycı kararı
**onay ekranından** (`/approvals/`) ya da REST API'den verir:

<p>
<img src="docs/faz3/img/onay-listesi.png" alt="Onay listesi" width="520">
<img src="docs/faz3/img/gorevler-ayriligi.png" alt="Kendi isteğini onaylama reddi" width="190">
</p>

Ekran parametreleri yalnız metin olarak gösterir. Görünmez ve yön değiştiren Unicode
karakterleri görünür yapar ve uyarır, çünkü prompt injection'a uğramış bir ajan onaycıyı
bu karakterlerle yanıltmaya çalışabilir.

```bash
# Bekleyenler (token'da scope: vetogate:approve olmalı)
curl -H "Authorization: Bearer $ONAYCI_TOKEN" http://localhost:8080/api/approvals?status=PENDING
# Onay / red (red için gerekçe zorunlu)
curl -X POST -H "Authorization: Bearer $ONAYCI_TOKEN" -H "Content-Type: application/json" \
     -d '{"reason":"kontrol ettim"}' http://localhost:8080/api/approvals/<id>/approve
```

İsteği yapan ajan ve adına çalıştığı kullanıcı kendi isteğini onaylayamaz. Onaylı çağrı
yalnız bir kez, kayıttaki argümanlarla yürür. Süresi dolan çağrı upstream'e hiç gitmez.

Upstream tanımı (`application.yml`):

```yaml
vetogate:
  upstreams:
    payments:                     # katalogda payments.* olur
      url: https://payments.internal/mcp
    db:                           # stdio: gateway alt süreç olarak başlatır
      command: npx
      args: [-y, some-mcp-server]
```

## Proje yapısı

```
vetogate-gateway/          Gateway (asıl ürün)
  catalog/                 Tek çağrı noktası, birleşik katalog, schema pinning
  policy/                  YAML policy yükleyici ve karar motoru
  approval/                Onay durum makinesi, REST API, webhook (Postgres)
  budget/                  Bütçe sayaçları, döngü kesici, devre API'si (Redis)
  audit/                   Hash-chained audit log, verify, checkpoints, audit API
  ui/                      Onay ekranını sunma, geliştirici girişi
  security/                JWT doğrulama, ajan/kullanıcı/oturum kimliği
  upstream/                Arkadaki MCP sunucularına HTTP ve stdio bağlantıları
  web/                     Korelasyon kimliği
vetogate-ui/               Approval and audit screens (Angular 22), embedded in the gateway jar
vetogate-audit-cli/        Independent audit chain verifier (no Spring, no gateway code)
vetogate-fake-payments/    Sahte ödeme MCP sunucusu (HTTP)
vetogate-fake-db/          Sahte müşteri veritabanı MCP sunucusu (HTTP ya da stdio)
vetogate-demo-agent/       Örnek ajan
docs/
  MIMARI.md                Resimli anlatım
  YOL-HARITASI.md          Fazlar ve "bitti" kriterleri
  ARASTIRMA.md             Pazar ve teknik araştırma
  adr/                     Mimari karar kayıtları
  faz0/                    İsim kontrolü, sürümler, ilk deneme sonucu
  faz1/ … faz5/            Phase results and known gaps
```

## Durum

🚧 **Early development.** Phases 0–5 are done: authenticated unified catalog, YAML policy,
schema pinning, durable human approval with a review screen, budgets and loop breaker, and a
hash-chained audit log with an independent verifier. Next: translating the remaining Turkish
code and docs to English, then Phase 6 (one-command demo, tests, docs).
Henüz üretimde kullanılmaya uygun değil.
