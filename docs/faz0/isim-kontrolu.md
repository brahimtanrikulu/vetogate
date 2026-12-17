# Faz 0 — İsim kontrolü

Tarih: 17 Aralık 2026.

Kontroller:
- GitHub: repo adında geçen sonuçlar (`api.github.com/search/repositories?q=AD+in:name`).
- Maven Central: `search.maven.org` metin araması.
- npm: `npm view`.
- Alan adı: DNS NS kaydı.
- Ürün adları: web araması.

## Sonuç tablosu

| Aday | GitHub | Maven | npm | Not |
|---|---|---|---|---|
| **Vetogate** | 0 | 0 | boş | **en temiz**. vetogate.com kayıtlı; .dev/.io/.org boş görünüyor |
| VetoMCP | 1 | bilinmiyor (zaman aşımı) | boş | jayclim/VetoMCP (0★). "Veto MCP" (jigyasudham) adlı bir MCP sunucusu var |
| QuorumGate | 5 | 0 | boş | LLM gateway'leri ve HITL quorum onay aracı (cocvn157). **Çakışıyor** |
| LedgerGate | 17 | 0 | boş | yuanweize/ledgergate-erpnext: MCP, ajan ve onaylı yürütme. **Çakışıyor** |
| Countersign | 306 | 0 | dolu | Ajan onay paneli (Gord1y), @countersign/mcp, IETF taslağı. **Çakışıyor** |
| DualKey | 34 | 0 | boş | wadeKeith/dualkey-agent: onay, policy, imzalı makbuz, MCP. **Çakışıyor** |

## Vetogate riski

"Veto" kökü bu alanda kullanılıyor:
- [PlawIO/veto](https://github.com/PlawIO/veto): Python, ajan araç çağrısı guardrail'i, YAML
  kurallar, onay kuyruğu. Kavram olarak yakın ama Python kütüphanesi, gateway değil.
- "Veto MCP" ve "withveto" (ticklayer) adlı MCP sunucuları.

Vetogate adının birebir kullanımı yok. Benzerlik orta düzeyde ve Java + gateway konumu
ayırt edici. GroupId önerisi: `dev.vetogate` (vetogate.dev alınırsa) ya da
`io.github.<kullanıcı>`.

Kaynaklar:
- [PlawIO/veto](https://github.com/PlawIO/veto)
- [Veto MCP](https://glama.ai/mcp/servers/jigyasudham/veto)
- [Countersign IETF taslağı](https://ftp.kaist.ac.kr/ietf/draft-kumaresan-counter-sign-00.html)
- [@countersign/mcp](https://socket.dev/npm/package/@countersign/mcp/diff/0.2.1)

## Karar

**Vetogate** (17 Aralık 2026, kullanıcı seçti).

- groupId: `dev.vetogate`, kök paket: `dev.vetogate`.
- Alan adı alınmadan önce GitHub repo adı ve groupId kesinleşmiş sayılmaz.
  Maven Central'da `dev.vetogate` groupId'sini kullanmak için alan adı doğrulaması
  gerekir. Alan adı alınmazsa `io.github.<kullanıcı>` kullanılır.
