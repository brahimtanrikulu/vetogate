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
| 🔀 | Birden çok MCP sunucusunu tek katalogda toplama (`payments.get_balance`) | ✅ İlk sürüm çalışıyor |
| 🪪 | Ajan ve kullanıcı kimliği (JWT) | 🚧 Faz 1 |
| 📏 | YAML politikalar, parametreye göre risk (`amount > 1000 → YÜKSEK`) | Faz 2 |
| 🧬 | Schema pinning: aracın tanımı sessizce değişirse durdurma | Faz 2 |
| 👤 | İnsan onayı: görevler ayrılığı, süre dolunca ret (fail-closed), restart'a dayanıklı | Faz 3 |
| ⚡ | Bütçe, hız limiti, döngü kesici | Faz 4 |
| 📜 | SHA-256 hash zincirli audit + `verify` | Faz 5 |
| 🎬 | `docker compose up` ile tek komutta demo | Faz 6 |

Ayrıntılı plan: [docs/YOL-HARITASI.md](docs/YOL-HARITASI.md)

## Teknoloji

Java 25 · Spring Boot 4.2 · Spring AI 2.1 · MCP Java SDK 2.2 · MCP spec **2026-07-28**
· PostgreSQL · Redis · Angular · JUnit 5 · Testcontainers

## Hızlı başlangıç

Gereksinim: **JDK 25**. Maven gerekmez, projedeki wrapper kullanılır.

```bash
# Testler: ajan → Vetogate → sahte ödeme sunucusu, uçtan uca
./mvnw test            # Windows: .\mvnw.cmd test
```

Elle çalıştırma (bir kez `install`, sonra iki terminal):

```bash
# 0) Modülleri yerel Maven deposuna kur (ilk seferde bir kez)
./mvnw install -DskipTests

# 1) Sahte ödeme MCP sunucusu (port 8081)
./mvnw -pl vetogate-fake-payments spring-boot:run

# 2) Vetogate (port 8080, MCP uç noktası: http://localhost:8080/mcp)
./mvnw -pl vetogate-gateway spring-boot:run
```

## Proje yapısı

```
vetogate-gateway/          Gateway (asıl ürün)
  catalog/                 GatewayToolRepository: tüm çağrıların geçtiği tek nokta
  upstream/                Arkadaki MCP sunucularına bağlantılar
vetogate-fake-payments/    Demo ve test için sahte ödeme MCP sunucusu
docs/
  MIMARI.md                Resimli anlatım
  YOL-HARITASI.md          Fazlar ve "bitti" kriterleri
  ARASTIRMA.md             Pazar ve teknik araştırma
  adr/                     Mimari karar kayıtları
  faz0/                    İsim kontrolü, sürümler, ilk deneme sonucu
```

## Durum

🚧 **Erken geliştirme.** Faz 0 tamamlandı: kararlar alındı ve ilk deneme uçtan uca çalışıyor.
Henüz üretimde kullanılmaya uygun değil.
