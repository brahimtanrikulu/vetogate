package dev.vetogate.gateway.security;

import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * Ajan kimliği: her istek geçerli bir JWT taşımalı (deny-by-default).
 * <p>
 * Yalnız onay ekranı statik kaynakları ({@code /approvals/**}, GET/HEAD), UI yapılandırma
 * ucu ({@code GET /api/ui/config}) ve açıksa yerel geliştirici girişi ({@code POST /api/dev/token})
 * token istemez.
 * <p>
 * JWT çözücü iki yoldan gelir:
 * <ul>
 * <li>Üretim: Spring Boot'un standart ayarları ({@code issuer-uri}, {@code jwk-set-uri},
 * {@code audiences}). {@link #agentClaimValidator} Boot'un çözücüsüne de eklenir.</li>
 * <li>Yerel geliştirme: {@code vetogate.security.dev-hmac-secret} (HS256).</li>
 * </ul>
 * İkisi de yoksa uygulama başlamaz.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private static final int MIN_DEV_SECRET_BYTES = 32;

    private static final String APPROVE_AUTHORITY = "SCOPE_vetogate:approve";

    private static final String ADMIN_AUTHORITY = "SCOPE_vetogate:admin";

    private static final String AUDIT_AUTHORITY = "SCOPE_vetogate:audit";

    // Angular bileşen stillerini çalışma zamanında <style> olarak eklediği için
    // style-src 'unsafe-inline' gerekir.
    private static final String UI_CSP = "default-src 'self'; script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; "
            + "connect-src 'self'; object-src 'none'; base-uri 'self'; "
            + "form-action 'self'; frame-ancestors 'none'";

    /**
     * Onay ekranı statik kaynakları ve SPA yolları ({@code /approvals/**}).
     * Statik dosyalar veri içermez; yalnız GET/HEAD açıktır, POST vb. reddedilir.
     */
    @Bean
    @Order(1)
    SecurityFilterChain uiSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/approvals", "/approvals/**")
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.FORWARD).permitAll()
                        .requestMatchers(HttpMethod.GET, "/approvals", "/approvals/**").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/approvals", "/approvals/**").permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(UI_CSP))
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(Customizer.withDefaults()))
                .build();
    }

    /**
     * Token gerektirmeyen UI yapılandırma ucu ve (yalnız açıksa) yerel geliştirici girişi.
     * API yanıtlarına UI CSP başlıkları eklenmez ve {@link CallerContextFilter} çalışmaz.
     */
    @Bean
    @Order(2)
    SecurityFilterChain publicApiSecurity(HttpSecurity http, AgentIdentityProperties properties) throws Exception {
        return http
                .securityMatchers(matchers -> {
                    matchers.requestMatchers(HttpMethod.GET, "/api/ui/config");
                    if (properties.isDevLoginEnabled()) {
                        matchers.requestMatchers(HttpMethod.POST, "/api/dev/token");
                    }
                })
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain gatewaySecurity(
            HttpSecurity http,
            AgentIdentityProperties properties,
            JsonMapper jsonMapper) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/api/approvals", "/api/approvals/**").hasAuthority(APPROVE_AUTHORITY)
                        .requestMatchers("/api/circuits", "/api/circuits/**").hasAuthority(ADMIN_AUTHORITY)
                        .requestMatchers("/api/audit", "/api/audit/**").hasAuthority(AUDIT_AUTHORITY)
                        .anyRequest().authenticated())
                .oauth2ResourceServer(server -> server.jwt(jwt -> { }))
                .exceptionHandling(exceptions -> exceptions.accessDeniedHandler((request, response, ex) -> {
                    String uri = request.getRequestURI();
                    String detail;
                    String title;
                    if (uri.startsWith("/api/audit")) {
                        detail = "Audit permission (vetogate:audit) is required for this operation";
                        title = "Forbidden";
                    }
                    else if (uri.startsWith("/api/circuits")) {
                        detail = "Bu işlem için yönetici yetkisi (vetogate:admin) gerekli";
                        title = "Yetkisiz işlem";
                    }
                    else {
                        detail = "Bu işlem için onay yetkisi (vetogate:approve) gerekli";
                        title = "Yetkisiz işlem";
                    }
                    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
                    problem.setTitle(title);
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    jsonMapper.writeValue(response.getOutputStream(), problem);
                }))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Bearer token'lı, durumsuz API: tarayıcı çerezi yok, CSRF koruması gereksiz.
                .csrf(csrf -> csrf.disable())
                .addFilterAfter(new CallerContextFilter(properties), AuthorizationFilter.class)
                .build();
    }

    /** Ajan kimliği claim'i olmayan token geçersizdir (401). */
    @Bean
    OAuth2TokenValidator<Jwt> agentClaimValidator(AgentIdentityProperties properties) {
        String claim = properties.claims().agent();
        return jwt -> {
            String agent = jwt.getClaimAsString(claim);
            return agent != null && !agent.isBlank()
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            "Token'da ajan kimliği yok: '" + claim + "' claim'i gerekli", null));
        };
    }

    /** Doğrulanmış çağıranı HTTP isteğinden MCP isteğinin bağlamına taşır. */
    @Bean
    McpTransportContextExtractor<ServerRequest> callerContextExtractor() {
        return request -> request.attribute(CallerContext.KEY)
                .filter(CallerContext.class::isInstance)
                .map(caller -> McpTransportContext.create(java.util.Map.of(CallerContext.KEY, caller)))
                .orElse(McpTransportContext.EMPTY);
    }

    @Bean
    @ConditionalOnProperty("vetogate.security.dev-hmac-secret")
    JwtDecoder devJwtDecoder(AgentIdentityProperties properties, OAuth2TokenValidator<Jwt> agentClaimValidator) {
        byte[] secret = properties.devHmacSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_DEV_SECRET_BYTES) {
            throw new IllegalStateException("vetogate.security.dev-hmac-secret en az " + MIN_DEV_SECRET_BYTES
                    + " bayt olmalı");
        }
        log.warn("Yerel geliştirme JWT çözücüsü (HS256) etkin. Üretimde issuer-uri ya da jwk-set-uri kullanın.");
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withSecretKey(new SecretKeySpec(secret, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        JwtClaimValidator<List<String>> audience = new JwtClaimValidator<>("aud",
                aud -> aud != null && aud.contains(properties.devAudience()));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefault(), audience, agentClaimValidator));
        return decoder;
    }
}
