package dev.vetogate.gateway.approval;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * İnsan onayı (HITL) ayarları ({@code vetogate.approval}).
 *
 * @param ttl           PENDING kaydın geçerlilik süresi
 * @param syncWait      ilk çağrıda senkron bekleme süresi (en çok 60 sn)
 * @param expiryCheck   süresi dolan kayıtları işaretleme aralığı
 * @param uiBaseUrl     onay ekranı temel adresi (ajan yanıtına ve webhook'a eklenir)
 * @param webhookUrl    doluysa PENDING oluşunca JSON POST gönderilecek adres
 * @param webhookSecret doluysa webhook gövdesi HMAC-SHA256 ile imzalanır
 */
@ConfigurationProperties("vetogate.approval")
public record ApprovalProperties(
        @DefaultValue("15m") Duration ttl,
        @DefaultValue("30s") Duration syncWait,
        @DefaultValue("30s") Duration expiryCheck,
        @DefaultValue("http://localhost:8080/approvals") String uiBaseUrl,
        String webhookUrl,
        String webhookSecret) {

    public static final Duration MAX_SYNC_WAIT = Duration.ofSeconds(60);

    public ApprovalProperties {
        ttl = ttl == null ? Duration.ofMinutes(15) : ttl;
        syncWait = syncWait == null ? Duration.ofSeconds(30) : syncWait;
        expiryCheck = expiryCheck == null ? Duration.ofSeconds(30) : expiryCheck;
        uiBaseUrl = (uiBaseUrl == null || uiBaseUrl.isBlank()) ? "http://localhost:8080/approvals" : uiBaseUrl.trim();
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("vetogate.approval.ttl pozitif olmalı");
        }
        if (syncWait.isNegative() || syncWait.compareTo(MAX_SYNC_WAIT) > 0) {
            throw new IllegalArgumentException("vetogate.approval.sync-wait 0 ile 60 saniye arasında olmalı");
        }
        if (expiryCheck.isZero() || expiryCheck.isNegative()) {
            throw new IllegalArgumentException("vetogate.approval.expiry-check pozitif olmalı");
        }
        if (webhookUrl != null && !webhookUrl.isBlank()) {
            URI uri = URI.create(webhookUrl.trim());
            if (!List.of("http", "https").contains(uri.getScheme())) {
                throw new IllegalArgumentException("vetogate.approval.webhook-url http ya da https olmalı");
            }
        }
    }

    /** Verilen onay kaydı için kullanıcıya gösterilecek onay linkini üretir. */
    public String approvalUrl(UUID id) {
        String base = uiBaseUrl.endsWith("/") ? uiBaseUrl.substring(0, uiBaseUrl.length() - 1) : uiBaseUrl;
        return base + "/" + id;
    }
}
