package dev.vetogate.gateway.security;

import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.crypto.spec.SecretKeySpec;

import dev.vetogate.gateway.tenancy.TenancyProperties;
import dev.vetogate.gateway.ui.UiProperties;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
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
 * Agent identity enforcement for Vetogate's endpoints: every protected Vetogate URL must carry a
 * valid JWT (deny-by-default), while paths outside Vetogate's matchers are left to the host
 * application's own security filter chains.
 * <p>
 * Only approval UI static assets ({@code /approvals/**}, GET/HEAD), the UI configuration
 * endpoint ({@code GET /api/ui/config}), local dev login ({@code POST /api/dev/token}) when
 * enabled, and Slack interactivity ({@code POST /api/slack/interactions}, authenticated via
 * Slack's HMAC-SHA256 request signature) when enabled do not require a JWT token.
 * <p>
 * The MCP endpoint matcher is read from {@value #MCP_ENDPOINT_PROPERTY} (default
 * {@value #DEFAULT_MCP_ENDPOINT}) rather than hard-coded.
 * <p>
 * The JWT decoder comes from one of three sources:
 * <ul>
 * <li>Dedicated bean: if the application context defines a {@link JwtDecoder} named
 * {@value #VETOGATE_JWT_DECODER_BEAN_NAME}, Vetogate's gateway chain uses it explicitly and leaves
 * any host {@link JwtDecoder} untouched.</li>
 * <li>Local development: when {@code vetogate.security.dev-hmac-secret} is set (and no
 * {@value #VETOGATE_JWT_DECODER_BEAN_NAME} bean is already registered), Vetogate registers its
 * HS256 dev decoder under that name (without {@code @Primary}).</li>
 * <li>Production default: Spring Boot's standard properties ({@code issuer-uri},
 * {@code jwk-set-uri}, {@code audiences}). {@link #agentClaimValidator} is also attached to Boot's
 * decoder.</li>
 * </ul>
 * Startup fails if no decoder is available.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    /** Optional bean name for a Vetogate-dedicated {@link JwtDecoder} inside a host application. */
    public static final String VETOGATE_JWT_DECODER_BEAN_NAME = "vetogateJwtDecoder";

    /** Spring AI property configuring the modern MCP HTTP endpoint path. */
    public static final String MCP_ENDPOINT_PROPERTY = "spring.ai.mcp.server.modern.mcp-endpoint";

    static final String DEFAULT_MCP_ENDPOINT = "/mcp";

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private static final int MIN_DEV_SECRET_BYTES = 32;

    private static final String APPROVE_AUTHORITY = "SCOPE_vetogate:approve";

    private static final String ADMIN_AUTHORITY = "SCOPE_vetogate:admin";

    private static final String AUDIT_AUTHORITY = "SCOPE_vetogate:audit";

    // Angular injects component styles as runtime <style> elements, requiring style-src 'unsafe-inline'.
    private static final String UI_CSP = "default-src 'self'; script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; "
            + "connect-src 'self'; object-src 'none'; base-uri 'self'; "
            + "form-action 'self'; frame-ancestors 'none'";

    /**
     * Approval UI static assets and SPA routes ({@code /approvals/**}).
     * Static files contain no sensitive data; only GET/HEAD are permitted, POST etc. are denied.
     * When OIDC sign-in is enabled, the CSP {@code connect-src} directive is extended with the
     * configured issuer origin so the browser can fetch discovery metadata and exchange tokens.
     */
    @Bean
    @Order(1)
    SecurityFilterChain uiSecurity(HttpSecurity http, UiProperties uiProperties) throws Exception {
        String csp = uiCsp(uiProperties);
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
                        .contentSecurityPolicy(policy -> policy.policyDirectives(csp))
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(Customizer.withDefaults()))
                .build();
    }

    private static String uiCsp(UiProperties uiProperties) {
        if (!uiProperties.oidcEnabled()) {
            return UI_CSP;
        }
        return UI_CSP.replace("connect-src 'self';",
                "connect-src 'self' " + uiProperties.oidcIssuerOrigin() + ";");
    }

    /**
     * Public UI configuration endpoint and (only when enabled) local dev login.
     * UI CSP headers are not applied to API responses and {@link CallerContextFilter} is skipped.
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

    /**
     * Slack interactivity webhook endpoint ({@code POST /api/slack/interactions}), created only
     * when Slack integration is enabled. Authentication is performed inside the controller via
     * Slack's HMAC-SHA256 request signature rather than a bearer JWT.
     */
    @Bean
    @Order(3)
    @ConditionalOnProperty(prefix = "vetogate.slack", name = "enabled", havingValue = "true")
    SecurityFilterChain slackInteractionSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatchers(matchers -> matchers.requestMatchers(HttpMethod.POST, "/api/slack/interactions"))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    @Bean
    @Order(4)
    SecurityFilterChain gatewaySecurity(
            HttpSecurity http,
            AgentIdentityProperties properties,
            TenancyProperties tenancyProperties,
            JsonMapper jsonMapper,
            Environment environment,
            BeanFactory beanFactory) throws Exception {
        String mcpEndpoint = normalizeMcpEndpoint(
                environment.getProperty(MCP_ENDPOINT_PROPERTY, DEFAULT_MCP_ENDPOINT));
        String mcpSubtree = "/".equals(mcpEndpoint) ? "/**" : mcpEndpoint + "/**";
        JwtDecoder dedicatedDecoder = resolveVetogateJwtDecoder(beanFactory);
        return http
                .securityMatcher(
                        mcpEndpoint, mcpSubtree,
                        "/api/approvals", "/api/approvals/**",
                        "/api/circuits", "/api/circuits/**",
                        "/api/audit", "/api/audit/**")
                .authorizeHttpRequests(requests -> {
                    requests.requestMatchers("/api/approvals", "/api/approvals/**").hasAuthority(APPROVE_AUTHORITY);
                    requests.requestMatchers("/api/circuits", "/api/circuits/**").hasAuthority(ADMIN_AUTHORITY);
                    if (tenancyProperties.enabled()) {
                        requests.requestMatchers("/api/audit/verify").access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasAuthority(AUDIT_AUTHORITY),
                                AuthorityAuthorizationManager.hasAuthority(ADMIN_AUTHORITY)));
                    }
                    requests.requestMatchers("/api/audit", "/api/audit/**").hasAuthority(AUDIT_AUTHORITY);
                    requests.anyRequest().authenticated();
                })
                .oauth2ResourceServer(server -> server.jwt(jwt -> {
                    if (dedicatedDecoder != null) {
                        jwt.decoder(dedicatedDecoder);
                    }
                }))
                .exceptionHandling(exceptions -> exceptions.accessDeniedHandler((request, response, ex) -> {
                    String uri = request.getRequestURI();
                    String detail;
                    String title;
                    if (tenancyProperties.enabled() && "/api/audit/verify".equals(uri)) {
                        detail = "Audit and admin permissions (vetogate:audit and vetogate:admin) are required for this operation";
                        title = "Forbidden";
                    }
                    else if (uri.startsWith("/api/audit")) {
                        detail = "Audit permission (vetogate:audit) is required for this operation";
                        title = "Forbidden";
                    }
                    else if (uri.startsWith("/api/circuits")) {
                        detail = "Admin permission (vetogate:admin) is required for this operation";
                        title = "Forbidden";
                    }
                    else {
                        detail = "Approval permission (vetogate:approve) is required for this operation";
                        title = "Forbidden";
                    }
                    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
                    problem.setTitle(title);
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    jsonMapper.writeValue(response.getOutputStream(), problem);
                }))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Stateless bearer-token API: no browser cookies, CSRF protection is unnecessary.
                .csrf(csrf -> csrf.disable())
                .addFilterAfter(new CallerContextFilter(properties, tenancyProperties, jsonMapper),
                        AuthorizationFilter.class)
                .build();
    }

    /** Tokens without an agent identity claim are rejected (401). */
    @Bean
    OAuth2TokenValidator<Jwt> agentClaimValidator(AgentIdentityProperties properties) {
        String claim = properties.claims().agent();
        return jwt -> {
            String agent = jwt.getClaimAsString(claim);
            return agent != null && !agent.isBlank()
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            "Missing agent identity in token: '" + claim + "' claim is required", null));
        };
    }

    /** Extracts the verified caller from the HTTP request into the MCP transport context. */
    @Bean
    McpTransportContextExtractor<ServerRequest> callerContextExtractor() {
        return request -> request.attribute(CallerContext.KEY)
                .filter(CallerContext.class::isInstance)
                .map(caller -> McpTransportContext.create(java.util.Map.of(CallerContext.KEY, caller)))
                .orElse(McpTransportContext.EMPTY);
    }

    @Bean(name = VETOGATE_JWT_DECODER_BEAN_NAME)
    @ConditionalOnProperty("vetogate.security.dev-hmac-secret")
    @ConditionalOnMissingBean(name = VETOGATE_JWT_DECODER_BEAN_NAME)
    JwtDecoder vetogateJwtDecoder(AgentIdentityProperties properties, OAuth2TokenValidator<Jwt> agentClaimValidator) {
        byte[] secret = properties.devHmacSecret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_DEV_SECRET_BYTES) {
            throw new IllegalStateException("vetogate.security.dev-hmac-secret must be at least "
                    + MIN_DEV_SECRET_BYTES + " bytes");
        }
        log.warn("Local development JWT decoder (HS256) is active. Use issuer-uri or jwk-set-uri in production.");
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

    static String normalizeMcpEndpoint(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MCP_ENDPOINT;
        }
        String normalized = raw.trim();
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static JwtDecoder resolveVetogateJwtDecoder(BeanFactory beanFactory) {
        if (beanFactory.containsBean(VETOGATE_JWT_DECODER_BEAN_NAME)
                && beanFactory.isTypeMatch(VETOGATE_JWT_DECODER_BEAN_NAME, JwtDecoder.class)) {
            return beanFactory.getBean(VETOGATE_JWT_DECODER_BEAN_NAME, JwtDecoder.class);
        }
        return null;
    }
}
