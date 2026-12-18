package dev.vetogate.gateway.policy;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.vetogate.gateway.tenancy.TenancyProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

/**
 * Exposes the active {@link PolicyDecider} as a Spring bean based on {@code vetogate.policy.engine}
 * and {@code vetogate.tenancy.enabled}.
 * <p>
 * In single-tenant {@code yaml} mode (default), loads the YAML policy file and exposes
 * {@link PolicyEngine}; startup fails (fail-closed) if the location is missing or the file is invalid.
 * In single-tenant {@code opa} mode, exposes {@link OpaPolicyDecider}; {@code vetogate.policy.location}
 * is optional and, when set, is loaded solely for static schema pins.
 * When multi-tenant mode is enabled, exposes a {@link TenantPolicyRouter} that loads each tenant's
 * optional YAML policy once at startup and delegates tenants without a dedicated policy to the global
 * decider.
 */
@Configuration(proxyBeanMethods = false)
public class PolicyConfig {

    private static final Logger log = LoggerFactory.getLogger(PolicyConfig.class);

    @Bean
    @ConditionalOnExpression("!'true'.equalsIgnoreCase('${vetogate.tenancy.enabled:false}') && 'yaml'.equalsIgnoreCase('${vetogate.policy.engine:yaml}'.trim())")
    PolicyEngine policyEngine(PolicyProperties properties, ResourceLoader resourceLoader) {
        String location = properties.location();
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("vetogate.policy.location is required. Set the VETOGATE_POLICY_LOCATION"
                    + " environment variable or run locally with the 'dev' profile.");
        }
        Policy policy = loadPolicy(location, resourceLoader);
        log.info("Policy loaded: engine=yaml version={} rules={} static_pins={} location={}",
                policy.policyVersion(), policy.rules().size(), policy.pins().size(), location);
        return new PolicyEngine(policy);
    }

    @Bean
    @ConditionalOnExpression("!'true'.equalsIgnoreCase('${vetogate.tenancy.enabled:false}') && 'opa'.equalsIgnoreCase('${vetogate.policy.engine:yaml}'.trim())")
    PolicyDecider opaPolicyDecider(PolicyProperties properties, ResourceLoader resourceLoader, JsonMapper jsonMapper) {
        Map<String, String> pins = Map.of();
        String location = properties.location();
        if (location != null && !location.isBlank()) {
            Policy policy = loadPolicy(location, resourceLoader);
            pins = policy.pins();
            log.info("Loaded static schema pins for OPA mode: static_pins={} location={}", pins.size(), location);
        }
        OpaPolicyDecider decider = new OpaPolicyDecider(properties.opa(), pins, jsonMapper);
        log.info("Policy engine configured: engine=opa url={} decision_path={} visible_path={} timeout={} version={} static_pins={}",
                properties.opa().normalizedUrl(), properties.opa().decisionPath(), properties.opa().visiblePath(),
                properties.opa().timeout(), decider.policyVersion(), pins.size());
        return decider;
    }

    @Bean
    @ConditionalOnProperty(prefix = "vetogate.tenancy", name = "enabled", havingValue = "true")
    PolicyDecider tenantPolicyRouter(
            PolicyProperties properties,
            TenancyProperties tenancyProperties,
            ResourceLoader resourceLoader,
            JsonMapper jsonMapper) {
        boolean anyTenantUsesGlobal = tenancyProperties.tenants().values().stream()
                .anyMatch(tenant -> tenant.policyLocation() == null);
        PolicyDecider globalDecider;
        if (properties.engine() == PolicyEngineType.OPA) {
            globalDecider = opaPolicyDecider(properties, resourceLoader, jsonMapper);
        }
        else if (anyTenantUsesGlobal || (properties.location() != null && !properties.location().isBlank())) {
            globalDecider = policyEngine(properties, resourceLoader);
        }
        else {
            globalDecider = new PolicyEngine(new Policy("none", "none", List.of(), Map.of()));
        }

        Map<String, PolicyDecider> tenantDeciders = new LinkedHashMap<>();
        for (Map.Entry<String, TenancyProperties.Tenant> entry : tenancyProperties.tenants().entrySet()) {
            String tenantId = entry.getKey();
            String tenantPolicyLocation = entry.getValue().policyLocation();
            if (tenantPolicyLocation != null) {
                Policy policy = loadPolicy(tenantPolicyLocation, resourceLoader);
                log.info("Tenant policy loaded: tenant={} engine=yaml version={} rules={} static_pins={} location={}",
                        tenantId, policy.policyVersion(), policy.rules().size(), policy.pins().size(),
                        tenantPolicyLocation);
                tenantDeciders.put(tenantId, new PolicyEngine(policy));
            }
            else {
                tenantDeciders.put(tenantId, globalDecider);
            }
        }
        log.info("Multi-tenant policy router active: tenants={} global_version={}",
                tenantDeciders.size(), globalDecider.policyVersion());
        return new TenantPolicyRouter(globalDecider, tenantDeciders);
    }

    private static Policy loadPolicy(String location, ResourceLoader resourceLoader) {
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
        return PolicyLoader.load(content);
    }
}
