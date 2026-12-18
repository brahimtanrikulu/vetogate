package dev.vetogate.gateway.pii;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for {@link PiiProperties} startup validation.
 */
class PiiPropertiesTest {

    @Test
    void disabledFactoryUsesExpectedDefaults() {
        PiiProperties properties = PiiProperties.disabled();

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.mode()).isEqualTo(PiiMaskMode.PARTIAL);
        assertThat(properties.detectors()).containsExactlyInAnyOrder("email", "phone", "card", "iban", "tr_id");
        assertThat(properties.tools()).containsExactly("*");
        assertThat(properties.custom()).isEmpty();
    }

    @Test
    void unknownDetectorNameFails() {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                Set.of("email", "ssn"),
                List.of("*"),
                Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown PII detector")
                .hasMessageContaining("ssn");
    }

    @Test
    void invalidCustomRegexFails() {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("*"),
                Map.of("employee_id", "[unclosed-group")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid regex")
                .hasMessageContaining("employee_id");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "BadName", "has-dash", "has space", "a12345678901234567890123456789012" })
    void invalidCustomDetectorNameFails(String badName) {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("*"),
                Map.of(badName, "EMP-[0-9]{4}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid custom PII detector name");
    }

    @Test
    void customDetectorConflictingWithBuiltInFails() {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("*"),
                Map.of("email", ".*")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("conflicts with built-in detector");
    }

    @Test
    void blankCustomRegexFails() {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("*"),
                Map.of("token_id", "   ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void validCustomDetectorIsAcceptedAloneOrListedInDetectors() {
        PiiProperties properties = new PiiProperties(
                true,
                PiiMaskMode.FULL,
                Set.of("email", "employee_id"),
                List.of("db.*"),
                Map.of("employee_id", "EMP-[0-9]{6}"));

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.mode()).isEqualTo(PiiMaskMode.FULL);
        assertThat(properties.detectors()).containsExactlyInAnyOrder("email", "employee_id");
        assertThat(properties.tools()).containsExactly("db.*");
        assertThat(properties.custom()).containsEntry("employee_id", "EMP-[0-9]{6}");
    }

    @Test
    void blankToolPatternFails() {
        assertThatThrownBy(() -> new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("   "),
                Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vetogate.pii.tools");
    }
}
