package dev.vetogate.sample.orders;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security rules owned by the host application.
 * <p>
 * A real service would enforce its own authentication here; this sample permits {@code /orders/**}
 * to show that the host keeps its own rules and Vetogate does not take over host paths.
 */
@Configuration(proxyBeanMethods = false)
public class HostSecurityConfig {

    @Bean
    @Order(100)
    SecurityFilterChain ordersSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/orders/**")
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .build();
    }
}
