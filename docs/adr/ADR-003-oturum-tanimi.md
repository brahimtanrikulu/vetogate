# ADR-003: Oturum tanımı

Durum: Kabul edildi, 17 Aralık 2026.

## Bağlam

2026-07-28 sürümünde `Mcp-Session-Id` ve `initialize` kaldırıldı. Protokolde oturum
kavramı yok. Ancak bütçe ("oturum başına N çağrı"), döngü tespiti ve audit
korelasyonu için bir oturuma ihtiyaç var.

## Karar

Oturumu gateway kendisi tanımlar ve oturum kimliği JWT'den gelir:

| Alan | Kaynak | Kullanım |
|---|---|---|
| `agent_id` | JWT `sub` ya da `azp` | ajan bazlı policy ve limit |
| `on_behalf_of` | JWT claim'i | görevler ayrılığı, kullanıcı limiti |
| `session_id` | JWT `sid` claim'i; yoksa gateway'in verdiği `X-Gateway-Session` | oturum limiti, döngü penceresi |
| `correlation_id` | her istek için gateway üretir | audit ve log |

- `sid` de `X-Gateway-Session` da yoksa gateway yeni bir oturum açar ve kimliğini yanıtta
  döner. Kimlik bir TTL ile (varsayılan 1 saat hareketsizlik) Redis'te tutulur.
- Oturum kimliği yalnız sayaç anahtarıdır, yetki vermez. Yetki her zaman JWT'den gelir.

## Sonuçlar

- Oturum kimliği göndermeyen ajan her istekte yeni oturum açıp oturum limitini atlayabilir.
  Bu yüzden **ajan ve kullanıcı limitleri her zaman ayrıca uygulanır**.
