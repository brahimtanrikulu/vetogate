package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import org.springframework.core.io.DefaultResourceLoader;

/** Geçersiz politika dosyalarının başlangıçta açık hatayla reddedildiğini doğrular. */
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
                Arguments.of("boş içerik", "", "boş"),
                Arguments.of("bozuk YAML sözdizimi", "version: \"1\"\nrules: [unclosed", "ayrıştırılamadı"),
                Arguments.of("bilinmeyen kök alanı", """
                        version: "1.0"
                        extraField: true
                        rules: []
                        """, "extraField"),
                Arguments.of("eksik version", """
                        rules: []
                        """, "version"),
                Arguments.of("boş version", """
                        version: "   "
                        rules: []
                        """, "version"),
                Arguments.of("eksik rules", """
                        version: "1.0"
                        """, "rules"),
                Arguments.of("bilinmeyen kural alanı", """
                        version: "1.0"
                        rules:
                          - id: r1
                            tools: ["a.b"]
                            effect: allow
                            bilinmeyen: 123
                        """, "bilinmeyen"),
                Arguments.of("eksik kural id", """
                        version: "1.0"
                        rules:
                          - tools: ["a.b"]
                            effect: allow
                        """, "id"),
                Arguments.of("geçersiz kural id biçimi", """
                        version: "1.0"
                        rules:
                          - id: Bad_Id
                            tools: ["a.b"]
                            effect: allow
                        """, "id"),
                Arguments.of("tekrar eden kural id", """
                        version: "1.0"
                        rules:
                          - id: dup-rule
                            tools: ["a.b"]
                            effect: allow
                          - id: dup-rule
                            tools: ["c.d"]
                            effect: deny
                        """, "dup-rule"),
                Arguments.of("eksik tools", """
                        version: "1.0"
                        rules:
                          - id: no-tools
                            effect: allow
                        """, "tools"),
                Arguments.of("boş tools listesi", """
                        version: "1.0"
                        rules:
                          - id: empty-tools
                            tools: []
                            effect: allow
                        """, "tools"),
                Arguments.of("eksik effect", """
                        version: "1.0"
                        rules:
                          - id: no-effect
                            tools: ["a.b"]
                        """, "effect"),
                Arguments.of("geçersiz effect", """
                        version: "1.0"
                        rules:
                          - id: bad-effect
                            tools: ["a.b"]
                            effect: permit
                        """, "effect"),
                Arguments.of("geçersiz risk", """
                        version: "1.0"
                        rules:
                          - id: bad-risk
                            tools: ["a.b"]
                            effect: allow
                            risk: CRITICAL
                        """, "risk"),
                Arguments.of("deny kuralında risk verilmesi", """
                        version: "1.0"
                        rules:
                          - id: deny-with-risk
                            tools: ["a.b"]
                            effect: deny
                            risk: HIGH
                        """, "deny-with-risk"),
                Arguments.of("when içinde bilinmeyen alan", """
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
                Arguments.of("when içinde eksik arg", """
                        version: "1.0"
                        rules:
                          - id: missing-arg
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - op: gt
                                value: 10
                        """, "arg"),
                Arguments.of("when içinde eksik value", """
                        version: "1.0"
                        rules:
                          - id: missing-val
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: gt
                        """, "value"),
                Arguments.of("geçersiz op", """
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
                Arguments.of("derlenmeyen matches regex", """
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
                Arguments.of("in işlemine tekil değer", """
                        version: "1.0"
                        rules:
                          - id: scalar-in
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: cur
                                op: in
                                value: "TRY"
                        """, "liste"),
                Arguments.of("not_in işlemine tekil değer", """
                        version: "1.0"
                        rules:
                          - id: scalar-not-in
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: cur
                                op: not_in
                                value: "TRY"
                        """, "liste"),
                Arguments.of("url_host_in işlemine tekil değer", """
                        version: "1.0"
                        rules:
                          - id: scalar-url-host
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: url
                                op: url_host_in
                                value: "api.example.com"
                        """, "liste"),
                Arguments.of("gt işlemine metin değer", """
                        version: "1.0"
                        rules:
                          - id: string-gt
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: gt
                                value: "1000"
                        """, "sayı"),
                Arguments.of("lte işlemine mantıksal değer", """
                        version: "1.0"
                        rules:
                          - id: bool-lte
                            tools: ["a.b"]
                            effect: allow
                            when:
                              - arg: amount
                                op: lte
                                value: true
                        """, "sayı"),
                Arguments.of("geçersiz pin hash biçimi", """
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
                new PolicyProperties("classpath:olmayan-policy.yml", PinChangeAction.BLOCK), loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bulunamadı");
    }
}
