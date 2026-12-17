package dev.vetogate.gateway.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Gateway'in güvenli çalışması için zorunlu ayarlar. Eksikse uygulama başlamaz.
 * <p>
 * {@code request-state-secret}: MRTR {@code requestState} değerlerini imzalayan anahtar.
 * Verilmezse Spring AI her süreçte rastgele bir anahtar üretir; yeniden başlatmada ve çok
 * örnekli çalışmada yarım kalan çok turlu istekler bozulur.
 */
@Component
public class RequiredSettings {

    static final String REQUEST_STATE_SECRET = "spring.ai.mcp.server.modern.request-state-secret";

    static final String DEV_LOGIN = "vetogate.security.dev-login";

    static final String DEV_HMAC_SECRET = "vetogate.security.dev-hmac-secret";

    public RequiredSettings(Environment environment) {
        String secret = environment.getProperty(REQUEST_STATE_SECRET);
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(REQUEST_STATE_SECRET
                    + " zorunlu (en az 32 bayt). VETOGATE_REQUEST_STATE_SECRET ortam değişkeniyle verin"
                    + " ya da yerelde 'dev' profiliyle çalıştırın.");
        }
        boolean devLogin = Boolean.parseBoolean(environment.getProperty(DEV_LOGIN, "false"));
        String devSecret = environment.getProperty(DEV_HMAC_SECRET);
        if (devLogin && (devSecret == null || devSecret.isBlank())) {
            throw new IllegalStateException(DEV_LOGIN + "=true iken " + DEV_HMAC_SECRET
                    + " boş olamaz. Geliştirici girişi için en az 32 baytlık dev-hmac-secret verin"
                    + " ya da dev-login ayarını kapatın.");
        }
    }
}
