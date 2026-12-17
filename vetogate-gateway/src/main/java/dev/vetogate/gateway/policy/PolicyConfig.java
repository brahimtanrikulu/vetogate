package dev.vetogate.gateway.policy;

import java.io.IOException;
import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

/**
 * Exposes the {@link PolicyEngine} core as a Spring bean.
 * If the policy location is missing or the file is invalid, startup fails (fail-closed).
 */
@Configuration(proxyBeanMethods = false)
public class PolicyConfig {

    private static final Logger log = LoggerFactory.getLogger(PolicyConfig.class);

    @Bean
    PolicyEngine policyEngine(PolicyProperties properties, ResourceLoader resourceLoader) {
        String location = properties.location();
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("vetogate.policy.location is required. Set the VETOGATE_POLICY_LOCATION"
                    + " environment variable or run locally with the 'dev' profile.");
        }
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("Policy file not found: " + location);
        }
        byte[] content;
        try (InputStream in = resource.getInputStream()) {
            content = in.readAllBytes();
        }
        catch (IOException e) {
            throw new IllegalStateException("Failed to read policy file: " + location, e);
        }
        Policy policy = PolicyLoader.load(content);
        log.info("Policy loaded: version={} rules={} static_pins={} location={}",
                policy.policyVersion(), policy.rules().size(), policy.pins().size(), location);
        return new PolicyEngine(policy);
    }
}
