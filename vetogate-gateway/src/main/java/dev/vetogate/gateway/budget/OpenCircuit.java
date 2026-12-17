package dev.vetogate.gateway.budget;

import java.time.Instant;

/**
 * Yönetim API'sinde ({@code GET /api/circuits}) dönülen açık devre özeti.
 *
 * @param id                devre kimliği (32 karakter küçük harf hex)
 * @param agentId           devreyi tetikleyen ajan
 * @param onBehalfOf        adına işlem yapılan kullanıcı (yoksa {@code null})
 * @param tool              katalog araç adı
 * @param openedAt          devrenin açıldığı zaman
 * @param retryAfterSeconds soğuma süresinin bitmesine kalan saniye
 */
public record OpenCircuit(
        String id,
        String agentId,
        String onBehalfOf,
        String tool,
        Instant openedAt,
        long retryAfterSeconds) {
}
