package dev.vetogate.gateway.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Ajan kimliği ayarları ({@code vetogate.security}).
 * <p>
 * Üretimde JWT doğrulaması Spring Boot'un standart ayarlarıyla yapılır
 * ({@code spring.security.oauth2.resourceserver.jwt.issuer-uri} ya da {@code jwk-set-uri}).
 * {@code dev-hmac-secret} yalnız yerel geliştirme içindir.
 *
 * @param claims        kimlik alanlarının JWT'deki claim adları
 * @param devHmacSecret doluysa HS256 ile imzalı yerel token'lar kabul edilir (en az 32 bayt)
 * @param devAudience   yerel token'larda beklenen {@code aud} değeri
 */
@ConfigurationProperties("vetogate.security")
public record AgentIdentityProperties(
        @DefaultValue Claims claims,
        String devHmacSecret,
        @DefaultValue("vetogate") String devAudience) {

    /**
     * @param agent      ajan kimliği; token'da yoksa istek 401 alır
     * @param onBehalfOf ajanın adına çalıştığı kullanıcı; isteğe bağlı
     * @param session    oturum kimliği; yoksa {@code X-Gateway-Session} başlığı ya da yeni oturum
     */
    public record Claims(
            @DefaultValue("sub") String agent,
            @DefaultValue("on_behalf_of") String onBehalfOf,
            @DefaultValue("sid") String session) {
    }
}
