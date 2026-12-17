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

## Uygulama notu (Faz 1, 17 Aralık 2026)

- `agent_id` varsayılan olarak `sub` claim'inden okunur; claim adları
  `vetogate.security.claims.agent`, `.on-behalf-of` ve `.session` ile değiştirilebilir.
  Ajan claim'i olmayan token 401 alır.
- `X-Gateway-Session` biçimi: 8-64 karakter; harf, rakam, `.`, `_`, `-`. Aksi 400.
- Redis'te oturum TTL'i Faz 4'e kaldı; Faz 1'de oturum kimliği yalnız üretilir, loglanır ve
  yanıtta döner.
