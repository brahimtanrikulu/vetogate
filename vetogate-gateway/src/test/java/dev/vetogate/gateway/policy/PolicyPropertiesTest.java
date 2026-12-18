package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.DefaultResourceLoader;

/** Unit tests for {@link PolicyProperties} binding, validation, and OPA pin loading. */
class PolicyPropertiesTest {

    @Test
    void defaultsUseYamlEngineAndExpectedOpaDefaults() {
        PolicyProperties bound = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("vetogate.policy", PolicyProperties.class);

        assertThat(bound.engine()).isEqualTo(PolicyEngineType.YAML);
        assertThat(bound.onPinChange()).isEqualTo(PinChangeAction.BLOCK);
        assertThat(bound.opa().url()).isNull();
        assertThat(bound.opa().decisionPath()).isEqualTo("vetogate/decision");
        assertThat(bound.opa().visiblePath()).isEqualTo("vetogate/visible");
        assertThat(bound.opa().timeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(bound.opa().versionLabel()).isEqualTo("opa");
    }

    @ParameterizedTest
    @ValueSource(strings = { "opa", "OPA", "Opa" })
    void bindsEngineCaseInsensitively(String engineValue) {
        Map<String, Object> props = Map.of(
                "vetogate.policy.engine", engineValue,
                "vetogate.policy.opa.url", "http://localhost:8181/");

        PolicyProperties bound = new Binder(new MapConfigurationPropertySource(props))
                .bindOrCreate("vetogate.policy", PolicyProperties.class);

        assertThat(bound.engine()).isEqualTo(PolicyEngineType.OPA);
        assertThat(bound.opa().normalizedUrl()).isEqualTo("http://localhost:8181");
        assertThat(bound.opa().decisionPath()).isEqualTo("vetogate/decision");
        assertThat(bound.opa().visiblePath()).isEqualTo("vetogate/visible");
        assertThat(bound.opa().timeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(bound.opa().versionLabel()).isEqualTo("opa");
    }

    @Test
    void opaEngineWithoutUrlFails() {
        assertThatThrownBy(() -> new PolicyProperties(null, PinChangeAction.BLOCK, PolicyEngineType.OPA, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.policy.opa.url");

        assertThatThrownBy(() -> new PolicyProperties(
                null, PinChangeAction.BLOCK, PolicyEngineType.OPA,
                new PolicyProperties.Opa("   ", "vetogate/decision", "vetogate/visible", Duration.ofSeconds(2), "opa")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.policy.opa.url");

        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("vetogate.policy.engine", "opa")));
        assertThatThrownBy(() -> binder.bindOrCreate("vetogate.policy", PolicyProperties.class))
                .isInstanceOf(BindException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/v1/data",
            "localhost:8181",
            "ftp://opa.internal:8181",
            "http:///missing-host",
            "https://",
            "http://opa.internal:8181?foo=bar",
            "http://opa.internal:8181#frag",
            "http://bad host:8181"
    })
    void invalidOpaUrlFails(String badUrl) {
        assertThatThrownBy(() -> new PolicyProperties.Opa(
                badUrl, "vetogate/decision", "vetogate/visible", Duration.ofSeconds(2), "opa"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.policy.opa.url");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "/",
            "/vetogate/decision",
            "vetogate/decision/",
            "vetogate//decision",
            "vetogate/bad-path",
            "vetogate/../secret",
            "vetogate/decision?x=1",
            "vetogate.decision"
    })
    void badDecisionOrVisiblePathFails(String badPath) {
        assertThatThrownBy(() -> new PolicyProperties.Opa(
                "http://localhost:8181", badPath, "vetogate/visible", Duration.ofSeconds(2), "opa"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("decision-path");

        assertThatThrownBy(() -> new PolicyProperties.Opa(
                "http://localhost:8181", "vetogate/decision", badPath, Duration.ofSeconds(2), "opa"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("visible-path");
    }

    @Test
    void nonPositiveTimeoutFails() {
        assertThatThrownBy(() -> new PolicyProperties.Opa(
                "http://localhost:8181", "vetogate/decision", "vetogate/visible", Duration.ZERO, "opa"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeout");

        assertThatThrownBy(() -> new PolicyProperties.Opa(
                "http://localhost:8181", "vetogate/decision", "vetogate/visible", Duration.ofMillis(-10), "opa"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeout");
    }

    @Test
    void policyConfigInOpaModeAllowsMissingLocationAndLoadsPinsWhenPresent(@TempDir Path tempDir) throws Exception {
        PolicyConfig config = new PolicyConfig();
        DefaultResourceLoader loader = new DefaultResourceLoader();
        JsonMapper jsonMapper = JsonMapper.builder().build();
        PolicyProperties.Opa opa = new PolicyProperties.Opa(
                "http://localhost:8181", "vetogate/decision", "vetogate/visible", Duration.ofSeconds(2), "prod");

        PolicyDecider withoutLocation = config.opaPolicyDecider(
                new PolicyProperties("", PinChangeAction.BLOCK, PolicyEngineType.OPA, opa), loader, jsonMapper);
        assertThat(withoutLocation).isInstanceOf(OpaPolicyDecider.class);
        assertThat(withoutLocation.pins()).isEmpty();
        assertThat(withoutLocation.policyVersion()).isEqualTo("opa:prod");

        String sha = "a".repeat(64);
        Path pinsFile = tempDir.resolve("pins.yml");
        Files.writeString(pinsFile, """
                version: "1.0"
                rules: []
                pins:
                  payments.get_balance: "%s"
                """.formatted(sha));

        PolicyDecider withLocation = config.opaPolicyDecider(
                new PolicyProperties(pinsFile.toUri().toString(), PinChangeAction.BLOCK, PolicyEngineType.OPA, opa),
                loader,
                jsonMapper);
        assertThat(withLocation.pins()).containsExactly(Map.entry("payments.get_balance", sha));
    }
}
