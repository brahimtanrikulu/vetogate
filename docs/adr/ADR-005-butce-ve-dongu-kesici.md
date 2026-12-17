# ADR-005: Bütçe sayaçları ve döngü kesici

Durum: Kabul edildi, 18 Aralık 2026.

## Bağlam

Faz 4'te bir ajanın ne kadar çağrı yapabileceği sınırlanacak ve kısır döngüye giren ajan
durdurulacak. Sayaçlar Redis'te tutulur (ADR-004). Bu ADR şunları sabitler: sayaç
algoritması, anahtar düzeni, döngü kesicinin kapsamı ve Redis'e erişilemezken davranış.

## Kararlar

**1. Sabit pencere, tek Lua script.**
- Her çağrıda tek bir Lua script çalışır. Sırayla şunlara bakar: açık devre, döngü sayacı ve
  üç kapsamın bütçe sayaçları.
- Önce hepsi kontrol edilir, ancak hepsi geçerse artırılır. Ret alan çağrı bütçeyi tüketmez.
- Script tek komut olarak atomik çalışır. Bu yüzden eşzamanlı 50 çağrıdan tam olarak limit
  kadarı geçer.
- Kayan pencere (sorted set) daha adil olurdu. Ama her çağrıda pencere başına O(log n) yazma
  getirir. Pencere sınırında limitin 2 katına kadar çağrı geçebilir; bu kabul edildi.

**2. Zaman Redis'ten alınır.**
- Pencere numarası `TIME` komutuyla Redis saatinden hesaplanır.
- Birden çok gateway örneğinin saati farklı olsa bile aynı pencereyi görürler.

**3. Üç kapsam: oturum, ajan, kullanıcı.**
- Oturum kimliği göndermeyen ajan her istekte yeni oturum alır (ADR-003). Bu yüzden oturum
  limiti tek başına atlatılabilir; ajan ve kullanıcı limitleri her zaman ayrıca uygulanır.
- Kullanıcı kapsamı `on_behalf_of` yoksa atlanır.
- Metrikler: çağrı sayısı, toplam upstream süresi ve ajanın beyan ettiği token.
  - Token beyanı `_meta["vetogate/tokens"]` alanından okunur.
  - Beyan doğrulanamaz. Dürüst ajanın maliyetini sınırlamaya yarar, saldırgana karşı koruma sağlamaz.

**4. Döngü kesici ajan + kullanıcı + araç düzeyindedir, oturuma bağlı değildir.**
- Aynı araç, aynı kanonik parametrelerle pencere içinde N kez görülürse N'inci çağrı reddedilir.
- Ardından o ajan + kullanıcı + araç için devre soğuma süresi boyunca açık kalır. Bu sürede
  farklı parametrelerle yapılan çağrı da reddedilir. Böylece döngüdeki ajan parametreyi biraz
  değiştirerek devam edemez.
- Devre elle sıfırlanabilir: `DELETE /api/circuits/{id}`, `vetogate:admin` scope'u gerekir.

**5. Anahtarlarda ham kimlik yok.**
- Ajan, kullanıcı ve araç adları anahtara SHA-256 özeti olarak girer.
- Böylece `:` ya da kontrol karakteri içeren bir ad, başka bir kapsamın sayacına yazamaz.
- Okunabilir bilgi devre kaydının değerinde (JSON) tutulur.

**6. Redis'e erişilemezse: varsayılan ret.**
- `vetogate.budget.on-redis-failure=deny` varsayılandır. `allow` seçilirse çağrı geçer ve
  uyarı loglanır.
- Komut ve bağlantı zaman aşımı 500 ms'dir. Karar hızlı verilir, ajan Redis'i beklerken askıda kalmaz.
- Süre kaydı çağrıdan sonra yapılır. Bu kaydın başarısız olması çağrıyı etkilemez.

**7. Muafiyetler.**
- `gateway.check_approval` sayılmaz, çünkü ajan bir onayı defalarca sorgular.
- `tools/list` sayılmaz.
- Politikanın reddettiği çağrı bütçeye hiç gitmez.

## Sonuçlar

- Çok anahtarlı script tek Redis düğümü ya da Sentinel varsayar. Redis Cluster için anahtarlara
  ortak hash etiketi (`{...}`) eklenmesi gerekir. Bu iş şimdilik yapılmadı.
- Sayaç kaybı (Redis yeniden başlatma) bütçeyi sıfırlar. Güvenlik kaydı kaybı değildir; audit
  Postgres'te tutulur (Faz 5).
