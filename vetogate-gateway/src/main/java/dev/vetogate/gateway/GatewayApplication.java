package dev.vetogate.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Standalone Vetogate gateway application.
 * <p>
 * Intentionally omits component scanning so the gateway gets all of its beans from
 * {@code vetogate-spring-boot-starter} auto-configuration, exactly like any host application.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(GatewayFallbackSecurity.class)
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
