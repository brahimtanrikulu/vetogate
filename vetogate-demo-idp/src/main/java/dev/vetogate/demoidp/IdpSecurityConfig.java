package dev.vetogate.demoidp;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Security configuration for the local demo OIDC identity provider.
 * <p>
 * All credentials in this class are public demo values and the RSA signing key pair is generated
 * ephemerally at startup. Local development and demos only; NEVER use in production.
 */
@Configuration(proxyBeanMethods = false)
public class IdpSecurityConfig {

    private static final String VETOGATE_AUDIENCE = "vetogate";

    private static final String DEMO_AGENT_CLIENT_ID = "demo-agent";

    /**
     * Authorization server protocol endpoints ({@code /.well-known/openid-configuration},
     * {@code /oauth2/authorize}, {@code /oauth2/token}, {@code /oauth2/jwks}, etc.).
     */
    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerSecurityFilterChain(HttpSecurity http) throws Exception {
        OAuth2AuthorizationServerConfigurer as = new OAuth2AuthorizationServerConfigurer();
        MediaTypeRequestMatcher htmlRequestMatcher = new MediaTypeRequestMatcher(MediaType.TEXT_HTML);
        htmlRequestMatcher.setIgnoredMediaTypes(Set.of(MediaType.ALL));
        return http
                .securityMatcher(as.getEndpointsMatcher())
                .with(as, server -> server.oidc(Customizer.withDefaults()))
                .authorizeHttpRequests(requests -> requests
                        // Silent sign-in (prompt=none) must reach the authorization endpoint even
                        // without a session, so it can answer login_required instead of showing
                        // the login page. The endpoint itself checks the user and the client.
                        .requestMatchers(IdpSecurityConfig::isSilentAuthorizationRequest).permitAll()
                        .anyRequest().authenticated())
                .cors(Customizer.withDefaults())
                .exceptionHandling(exceptions -> exceptions
                        .defaultAuthenticationEntryPointFor(
                                new LoginUrlAuthenticationEntryPoint("/login"),
                                htmlRequestMatcher)
                        .defaultAuthenticationEntryPointFor(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                                AnyRequestMatcher.INSTANCE))
                .build();
    }

    private static boolean isSilentAuthorizationRequest(HttpServletRequest request) {
        return "GET".equals(request.getMethod())
                && "/oauth2/authorize".equals(request.getRequestURI())
                && "none".equals(request.getParameter("prompt"));
    }

    /** Default filter chain for interactive form login and CORS preflight requests. */
    @Bean
    @Order(2)
    SecurityFilterChain defaultSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .cors(Customizer.withDefaults())
                .formLogin(form -> form.loginPage("/login").permitAll())
                .build();
    }

    /**
     * CORS configuration allowing the approval UI origin to fetch OIDC discovery metadata and
     * exchange authorization codes cross-origin.
     */
    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${vetogate.idp.allowed-origins:http://localhost:8080}") List<String> allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins.stream()
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList());
        configuration.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    /**
     * In-memory demo users with public {@code {noop}} passwords (local demo only;
     * NEVER use in production):
     * <ul>
     * <li>{@code mehmet} / {@code mehmet}: {@code vetogate:approve}, {@code vetogate:audit},
     * {@code vetogate:admin}</li>
     * <li>{@code ayse} / {@code ayse}: {@code vetogate:approve} only</li>
     * </ul>
     */
    @Bean
    UserDetailsService userDetailsService() {
        // Public demo credentials; NEVER use in production.
        UserDetails mehmet = User.withUsername("mehmet")
                .password("{noop}mehmet")
                .authorities("vetogate:approve", "vetogate:audit", "vetogate:admin")
                .build();
        UserDetails ayse = User.withUsername("ayse")
                .password("{noop}ayse")
                .authorities("vetogate:approve")
                .build();
        return new InMemoryUserDetailsManager(mehmet, ayse);
    }

    /** Ephemeral 2048-bit RSA signing key pair generated on startup (local demo only). */
    @Bean
    JWKSource<SecurityContext> jwkSource() {
        KeyPair keyPair = generateRsaKey();
        RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
        RSAPrivateKey privateKey = (RSAPrivateKey) keyPair.getPrivate();
        RSAKey rsaKey = new RSAKey.Builder(publicKey)
                .privateKey(privateKey)
                .keyID(UUID.randomUUID().toString())
                .build();
        return new ImmutableJWKSet<>(new JWKSet(rsaKey));
    }

    /**
     * Customizes issued JWT access tokens:
     * <ul>
     * <li>Always sets {@code aud} to {@code ["vetogate"]}.</li>
     * <li>For {@code authorization_code} grants, replaces {@code scope} with the intersection of
     * authorized scopes and the user's authorities (excluding {@code openid}).</li>
     * <li>For the {@code demo-agent} {@code client_credentials} client, adds {@code on_behalf_of}.</li>
     * </ul>
     */
    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> jwtTokenCustomizer(
            @Value("${vetogate.idp.agent-on-behalf-of:ayse}") String agentOnBehalfOf) {
        return context -> {
            if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
                return;
            }
            context.getClaims().audience(List.of(VETOGATE_AUDIENCE));

            AuthorizationGrantType grantType = context.getAuthorizationGrantType();
            if (AuthorizationGrantType.AUTHORIZATION_CODE.equals(grantType)) {
                Authentication principal = context.getPrincipal();
                Set<String> userAuthorities = principal == null
                        ? Set.of()
                        : principal.getAuthorities().stream()
                                .map(GrantedAuthority::getAuthority)
                                .collect(Collectors.toSet());
                Set<String> grantedScopes = context.getAuthorizedScopes().stream()
                        .filter(scope -> !"openid".equals(scope))
                        .filter(userAuthorities::contains)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                context.getClaims().claim("scope", grantedScopes);
            }
            else if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(grantType)
                    && DEMO_AGENT_CLIENT_ID.equals(context.getRegisteredClient().getClientId())
                    && agentOnBehalfOf != null
                    && !agentOnBehalfOf.isBlank()) {
                context.getClaims().claim("on_behalf_of", agentOnBehalfOf.trim());
            }
        };
    }

    private static KeyPair generateRsaKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("RSA KeyPairGenerator is unavailable", e);
        }
    }
}
