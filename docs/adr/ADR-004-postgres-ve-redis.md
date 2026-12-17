# ADR-004: Neden Postgres ve Redis

Durum: Kabul edildi, 17 Aralık 2026.

## Karar

**Postgres:** onay kayıtları, policy sürümleri, schema pin'leri ve audit zinciri.

Gerekçeler:
- Onay durum geçişleri transaction ve optimistic locking ister.
- Restart'ta kayıp kabul edilemez.
- Audit zincirinin sıralı tek yazıcısı advisory lock ile sağlanır.
- Sorgulanabilir geçmiş gerekir (audit arama ekranı).

**Redis:** rate limit sayaçları, döngü pencereleri ve oturum TTL'leri.

Gerekçeler:
- Her araç çağrısında atomik artış ve süre sonu gerekir (`INCR` + `EXPIRE`, Lua script).
- Birden fazla gateway örneği aynı sayaçları paylaşır.
- Sayaç kaybı güvenlik kaydı kaybı değildir.

**Redis'e erişilemezse:** varsayılan davranış fail-closed, yani çağrı reddedilir.
`budget.on-redis-failure=deny|allow` ile yapılandırılabilir ve karar audit'e yazılır.

## Reddedilen seçenek

Sayaçları da Postgres'te tutmak. Her çağrıda yazma yükü ve satır kilidi çekişmesi
oluşturur. Tek örnekli demo için yeterli olurdu, ama çok örnekli senaryoyu anlatmak
için Redis gerekiyor.
