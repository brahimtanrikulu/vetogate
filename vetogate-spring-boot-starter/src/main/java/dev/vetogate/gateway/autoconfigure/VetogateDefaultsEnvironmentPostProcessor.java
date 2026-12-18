package dev.vetogate.gateway.autoconfigure;

import java.io.IOException;
import java.util.List;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

/**
 * Loads {@code classpath:vetogate-defaults.yml} at the lowest property source precedence so any
 * property configured by the host application wins.
 */
public class VetogateDefaultsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String PROPERTY_SOURCE_NAME = "vetogateDefaults";

    private static final String DEFAULTS_LOCATION = "vetogate-defaults.yml";

    public VetogateDefaultsEnvironmentPostProcessor() {
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            return;
        }
        if (Boolean.FALSE.equals(environment.getProperty("vetogate.enabled", Boolean.class))) {
            return;
        }
        String excluded = environment.getProperty("spring.autoconfigure.exclude");
        if (excluded != null && excluded.contains(VetogateAutoConfiguration.class.getName())) {
            return;
        }
        Resource resource = new ClassPathResource(DEFAULTS_LOCATION);
        if (!resource.exists()) {
            throw new IllegalStateException("Missing classpath resource: " + DEFAULTS_LOCATION);
        }
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        try {
            List<PropertySource<?>> sources = loader.load(PROPERTY_SOURCE_NAME, resource);
            for (PropertySource<?> source : sources) {
                environment.getPropertySources().addLast(source);
            }
        }
        catch (IOException e) {
            throw new IllegalStateException("Failed to load " + DEFAULTS_LOCATION, e);
        }
    }
}
