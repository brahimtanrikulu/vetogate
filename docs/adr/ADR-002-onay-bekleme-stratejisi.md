# ADR-002: İnsan onayı beklerken bağlantı stratejisi

Durum: Kabul edildi, 17 Aralık 2026. Tasks extension maddesi Faz 3'te doğrulanacak.

## Bağlam

HIGH riskli bir çağrının onayı dakikalar ya da saatler sürebilir. Bu süre boyunca HTTP
bağlantısını açık tutmak sorun çıkarır:
- load balancer ve proxy zaman aşımları,
- 2026-07-28 stateless modeliyle çelişki,
- yeniden başlatmada kayıp.

MRTR'deki elicitation girdiyi **isteği başlatan istemciden** ister. Görevler ayrılığı
gereği onay ise **başka bir kişiden** gelmeli. Bu yüzden elicitation onay kanalı
olarak kullanılamaz.

## Karar

1. Onay kaydı her zaman önce Postgres'e `PENDING` olarak yazılır. Kaynak gerçek budur.
2. **Kısa senkron bekleme:** gateway en fazla `approval.sync-wait`
   (varsayılan 30 sn, üst sınır 60 sn) bekler. Bu sürede karar gelirse sonucu doğrudan
   döner.
3. **Süre içinde karar gelmezse** araç sonucu `isError=true` olarak döner ve şunları
   taşır:
   - `approval_id`,
   - durum `PENDING`,
   - onay ekranı linki.

   Ayrıca gateway kataloğuna `gateway.check_approval(approval_id)` aracı eklenir. Ajan
   bu araçla durumu sorgular. APPROVED olduğunda gateway asıl çağrıyı **bir kez**
   upstream'e iletir (idempotency key) ve sonucu bu araçtan döner.
4. **Tasks extension:** istemci `io.modelcontextprotocol/tasks` desteğini bildirirse
   PENDING çağrı bir task handle'ı olarak döner. Spring AI 2.1 / SDK 2.2'nin desteği
   Faz 3'te doğrulanacak. Destek yoksa 3. madde tek yol olur.
5. **Fail-closed:** `EXPIRED` ya da `REJECTED` çağrı upstream'e asla gitmez. Süre
   dolduğunda `check_approval` reddi döner.

## Sonuçlar

- Her MCP istemcisiyle çalışır, özel bir istemci desteği gerekmez.
- Ajanın `check_approval`'ı çağırması gerekir. Demo ajanı bunu yapacak. Gerçek LLM
  ajanları için araç açıklaması yönlendirici yazılacak.
