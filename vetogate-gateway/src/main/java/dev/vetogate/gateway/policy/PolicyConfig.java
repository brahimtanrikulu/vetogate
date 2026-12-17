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
 * {@link PolicyEngine} çekirdeğini Spring bean olarak sunar.
 * Politika konumu eksik ya da dosya geçersizse uygulama başlamaz (fail-closed).
 */
@Configuration(proxyBeanMethods = false)
public class PolicyConfig {

    private static final Logger log = LoggerFactory.getLogger(PolicyConfig.class);

    @Bean
    PolicyEngine policyEngine(PolicyProperties properties, ResourceLoader resourceLoader) {
        String location = properties.location();
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("vetogate.policy.location zorunlu. VETOGATE_POLICY_LOCATION ortam"
                    + " değişkeniyle verin ya da yerelde 'dev' profiliyle çalıştırın.");
        }
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("Policy dosyası bulunamadı: " + location);
        }
        byte[] content;
        try (InputStream in = resource.getInputStream()) {
            content = in.readAllBytes();
        }
        catch (IOException e) {
            throw new IllegalStateException("Policy dosyası okunamadı: " + location, e);
        }
        Policy policy = PolicyLoader.load(content);
        log.info("Politika yüklendi: sürüm={} kural={} sabit_pin={} konum={}",
                policy.policyVersion(), policy.rules().size(), policy.pins().size(), location);
        return new PolicyEngine(policy);
    }
}
