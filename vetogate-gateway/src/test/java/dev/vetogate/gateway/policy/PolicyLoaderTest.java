package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.core.io.DefaultResourceLoader;

/** Verifies that invalid policy files are rejected at startup with clear errors. */
class PolicyLoaderTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidPolicies")
    void rejectsInvalidPolicy(String caseName, String yaml, String expectedMessageFragment) {
        assertThatThrownBy(() -> PolicyLoader.load(yaml))
                .as(caseName)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(expectedMessageFragment);
    }

    static Stream<Arguments> invalidPolicies() {
        return Stream.of(
                Arguments.of("empty content", "", "empty"),
                Arguments.of("malformed YAML syntax", "version: \"1\"\nrules: [unclosed", "Failed to parse"),
                Arguments.of("unknown root field", """
                        version: "1.0"
                        extraField: true
                        rules: []
                        """, "extraField"),
                Arguments.of("missing version", """
                        rules: []
                        """, "version"),
                Arguments.of("blank version", """
                        version: "   "
                        rules: []
                        """, "version"),
                Arguments.of("missing rules", """
                        version: "1.0"
                        """, "rules"),
                Arguments.of("unknown rule field", """
                        version: "1.0"
                        rules:
                          - id: r1
                            tools: ["a.b"]
                            effect: allow
                            unknownField: 123
                        """, "unknownField"),
                Arguments.of("missing rule id", """
                        version: "1.0"
                        rules:
                          - tools: ["a.b"]
                            effect: allow
                        """, "id"),
                Arguments.of("invalid rule id format", """
                        version: "1.0"
                        rules:
                          - id: Bad_Id
                            tools: ["a.b"]
                            effect: allow
                        """, "id"),
                Arguments.of("duplicate rule id", """
                        version: "1.0"
                        rules:
                          - id: dup-rule
                            tools: ["a.b"]
                            effect: allow
                          - id: dup-rule
                            tools: ["c.d"]
                            effect: deny
                        """, "dup-rule"),
                Arguments.of("missing tools", """
                        version: "1.0"
                        rules:
                          - id: no-tools
                            effect: allow
                        """, "tools"),
                Arguments.of("empty tools list", """
                        version: "1.0"
                        rules:
                          - id: empty-tools
                            tools: []
                            effect: allow
                        """, "tools"),
                Arguments.of("missing effect", """
                        version: "1.0"
                        rules:
                          - id: no-effect
                            tools: ["a.b"]
                        """, "effect"),
                Arguments.of("invalid effect", """
                        version: "1.0"
                        rules:
                          - id: bad-effect
                            tools: ["a.b"]
                            effect: permit
                        """, "effect"),
                Arguments.of("invalid risk", """
                        version: "1.0"
                        rules:
                          - id: bad-risk
                            tools: ["a.b"]
                            effect: allow
                            risk: CRITICAL
                        """, "risk"),
                Arguments.of("risk specified on deny rule", """
                        version: "1.0"
                        rules:
                          - id: deny-with-risk
                            tools: ["a.b"]
                            effect: deny
                            risk: HIGH
                        """, "deny-with-risk"),
                Arguments.of("unknown field inside when", """
                        version: "1.0"
                        rules:
                          - id: bad-when-field
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: gt
                                value: 10
                                extra: 1
                        """, "extra"),
                Arguments.of("missing arg inside when", """
                        version: "1.0"
                        rules:
                          - id: missing-arg
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - op: gt
                                value: 10
                        """, "arg"),
                Arguments.of("missing value inside when", """
                        version: "1.0"
                        rules:
                          - id: missing-val
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: gt
                        """, "value"),
                Arguments.of("invalid op", """
                        version: "1.0"
                        rules:
                          - id: bad-op
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: x
                                op: starts_with
                                value: "a"
                        """, "starts_with"),
                Arguments.of("uncompilable matches regex", """
                        version: "1.0"
                        rules:
                          - id: bad-regex
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: code
                                op: matches
                                value: "[unclosed"
                        """, "regex"),
                Arguments.of("scalar value for in operator", """
                        version: "1.0"
                        rules:
                          - id: scalar-in
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: cur
                                op: in
                                value: "TRY"
                        """, "list"),
                Arguments.of("scalar value for not_in operator", """
                        version: "1.0"
                        rules:
                          - id: scalar-not-in
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: cur
                                op: not_in
                                value: "TRY"
                        """, "list"),
                Arguments.of("scalar value for url_host_in operator", """
                        version: "1.0"
                        rules:
                          - id: scalar-url-host
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: url
                                op: url_host_in
                                value: "api.example.com"
                        """, "list"),
                Arguments.of("string value for gt operator", """
                        version: "1.0"
                        rules:
                          - id: string-gt
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: gt
                                value: "1000"
                        """, "number"),
                Arguments.of("boolean value for lte operator", """
                        version: "1.0"
                        rules:
                          - id: bool-lte
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: lte
                                value: true
                        """, "number"),
                Arguments.of("invalid pin hash format", """
                        version: "1.0"
                        rules: []
                        pins:
                          payments.get_balance: "not-a-sha256"
                        """, "pins.payments.get_balance"));
    }

    @Test
    void policyConfigRejectsMissingOrNonExistentLocation() {
        PolicyConfig config = new PolicyConfig();
        DefaultResourceLoader loader = new DefaultResourceLoader();

        assertThatThrownBy(() -> config.policyEngine(new PolicyProperties("", PinChangeAction.BLOCK), loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("vetogate.policy.location");

        assertThatThrownBy(() -> config.policyEngine(
                new PolicyProperties("classpath:missing-policy.yml", PinChangeAction.BLOCK), loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not found");
    }
}
