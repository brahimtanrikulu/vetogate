package dev.vetogate.gateway.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import dev.vetogate.gateway.security.AgentIdentityProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests for {@link UiProperties} validation, normalization, origin extraction, and
 * {@link UiConfigController} serialization.
 */
class UiPropertiesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void disabledWhenOidcSettingsAreAbsentOrBlank() {
        UiProperties nullOidc = new UiProperties(null);
        assertThat(nullOidc.oidcEnabled()).isFalse();
        assertThat(nullOidc.oidcIssuerOrigin()).isNull();
        assertThat(nullOidc.oidc().scope()).isEqualTo(UiProperties.Oidc.DEFAULT_SCOPE);

        UiProperties blankOidc = new UiProperties(new UiProperties.Oidc("   ", "", null));
        assertThat(blankOidc.oidcEnabled()).isFalse();
        assertThat(blankOidc.oidc().issuer()).isNull();
        assertThat(blankOidc.oidc().clientId()).isNull();
        assertThat(blankOidc.oidc().normalizedIssuer()).isNull();
        assertThat(blankOidc.oidcIssuerOrigin()).isNull();
    }

    @Test
    void acceptsHttpAndHttpsIssuersAndComputesOriginAndNormalizedIssuer() {
        UiProperties httpsWithPath = new UiProperties(
                new UiProperties.Oidc("https://idp.example.test/realms/x/", "vetogate-ui", null));
        assertThat(httpsWithPath.oidcEnabled()).isTrue();
        assertThat(httpsWithPath.oidc().normalizedIssuer()).isEqualTo("https://idp.example.test/realms/x");
        assertThat(httpsWithPath.oidcIssuerOrigin()).isEqualTo("https://idp.example.test");
        assertThat(httpsWithPath.oidc().scope()).isEqualTo("openid vetogate:approve vetogate:audit");

        UiProperties httpWithPort = new UiProperties(
                new UiProperties.Oidc("http://localhost:9000/", "vetogate-ui", "openid vetogate:approve"));
        assertThat(httpWithPort.oidcEnabled()).isTrue();
        assertThat(httpWithPort.oidc().normalizedIssuer()).isEqualTo("http://localhost:9000");
        assertThat(httpWithPort.oidcIssuerOrigin()).isEqualTo("http://localhost:9000");
        assertThat(httpWithPort.oidc().scope()).isEqualTo("openid vetogate:approve");
    }

    @Test
    void rejectsIssuerWithoutClientId() {
        assertThatThrownBy(() -> new UiProperties.Oidc("https://idp.example.test", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("client-id");

        assertThatThrownBy(() -> new UiProperties.Oidc("https://idp.example.test", "   ", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("client-id");
    }

    @Test
    void rejectsClientIdWithoutIssuer() {
        assertThatThrownBy(() -> new UiProperties.Oidc(null, "vetogate-ui", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("issuer");

        assertThatThrownBy(() -> new UiProperties.Oidc("   ", "vetogate-ui", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("issuer");
    }

    @ParameterizedTest
    @MethodSource("invalidIssuers")
    void rejectsInvalidIssuerUrls(String invalidIssuer) {
        assertThatThrownBy(() -> new UiProperties.Oidc(invalidIssuer, "vetogate-ui", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<String> invalidIssuers() {
        return Stream.of(
                "/realms/x",
                "idp.example.test/realms/x",
                "ftp://idp.example.test",
                "javascript:alert(1)",
                "http:///missing-host",
                "https://",
                "https://idp.example.test/realms/x?foo=bar",
                "https://idp.example.test?",
                "https://idp.example.test/realms/x#fragment",
                "https://idp.example.test#",
                "https://idp.example.test/bad path");
    }

    @Test
    void uiConfigControllerStripsTrailingSlashAndSerializesNullOidc() {
        AgentIdentityProperties identity = new AgentIdentityProperties(
                new AgentIdentityProperties.Claims("sub", "on_behalf_of", "sid"),
                null,
                "vetogate",
                false);

        UiConfigController disabledController = new UiConfigController(identity, new UiProperties(null));
        JsonNode disabledJson = JSON.readTree(JSON.writeValueAsString(disabledController.config()));
        assertThat(disabledJson.get("devLogin").booleanValue()).isFalse();
        assertThat(disabledJson.has("oidc")).isTrue();
        assertThat(disabledJson.get("oidc").isNull()).isTrue();

        UiProperties enabled = new UiProperties(
                new UiProperties.Oidc("https://idp.example.test/realms/x/", "vetogate-ui", null));
        UiConfigController enabledController = new UiConfigController(identity, enabled);
        JsonNode enabledJson = JSON.readTree(JSON.writeValueAsString(enabledController.config()));
        assertThat(enabledJson.get("oidc").get("issuer").asString())
                .isEqualTo("https://idp.example.test/realms/x");
        assertThat(enabledJson.get("oidc").get("clientId").asString()).isEqualTo("vetogate-ui");
        assertThat(enabledJson.get("oidc").get("scope").asString())
                .isEqualTo("openid vetogate:approve vetogate:audit");
    }
}
