package dev.vetogate.gateway.pii;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import io.modelcontextprotocol.modern.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Plain unit tests for {@link PiiMasker} and its built-in and custom detectors.
 */
class PiiMaskerTest {

    private static final PiiMasker PARTIAL_MASKER = new PiiMasker(new PiiProperties(
            true,
            PiiMaskMode.PARTIAL,
            PiiProperties.BUILT_IN_DETECTORS,
            PiiProperties.DEFAULT_TOOLS,
            Map.of()));

    private static final PiiMasker FULL_MASKER = new PiiMasker(new PiiProperties(
            true,
            PiiMaskMode.FULL,
            PiiProperties.BUILT_IN_DETECTORS,
            PiiProperties.DEFAULT_TOOLS,
            Map.of()));

    @ParameterizedTest(name = "{0}")
    @MethodSource("partialPositiveCases")
    void masksDetectedPiiInPartialMode(
            String caseName,
            String input,
            String expectedText,
            Map<String, Integer> expectedCounts) {
        MaskedText result = PARTIAL_MASKER.mask(input);

        assertThat(result.masked()).as(caseName).isTrue();
        assertThat(result.text()).as(caseName).isEqualTo(expectedText);
        assertThat(result.counts()).as(caseName).containsExactlyInAnyOrderEntriesOf(expectedCounts);
    }

    static Stream<Arguments> partialPositiveCases() {
        return Stream.of(
                Arguments.of("email simple",
                        "one@example.com",
                        "o***@example.com",
                        Map.of("email", 1)),
                Arguments.of("email in sentence with trailing period",
                        "Contact billing@corp.example.",
                        "Contact b***@corp.example.",
                        Map.of("email", 1)),
                Arguments.of("email with plus tag and subdomain",
                        "first.last+tag@sub.example.co.uk",
                        "f***@sub.example.co.uk",
                        Map.of("email", 1)),
                Arguments.of("phone international TR spaced",
                        "+90 532 000 00 01",
                        "+90 *** *** ** 01",
                        Map.of("phone", 1)),
                Arguments.of("phone international UK spaced",
                        "+44 20 7946 0000",
                        "+44 ** **** **00",
                        Map.of("phone", 1)),
                Arguments.of("phone international US with parens and dash",
                        "+1 (555) 123-4567",
                        "+1 (***) ***-**67",
                        Map.of("phone", 1)),
                Arguments.of("phone international compact",
                        "+905320000001",
                        "+90********01",
                        Map.of("phone", 1)),
                Arguments.of("phone Turkish mobile spaced",
                        "0532 000 00 01",
                        "05** *** ** 01",
                        Map.of("phone", 1)),
                Arguments.of("phone Turkish mobile compact",
                        "05321234567",
                        "05*******67",
                        Map.of("phone", 1)),
                Arguments.of("card spaced Luhn valid",
                        "4111 1111 1111 1111",
                        "**** 1111",
                        Map.of("card", 1)),
                Arguments.of("card dashed Luhn valid",
                        "4111-1111-1111-1111",
                        "**** 1111",
                        Map.of("card", 1)),
                Arguments.of("card compact Luhn valid",
                        "4111111111111111",
                        "**** 1111",
                        Map.of("card", 1)),
                Arguments.of("IBAN spaced valid mod-97",
                        "TR33 0006 1005 1978 6457 8413 26",
                        "TR33****1326",
                        Map.of("iban", 1)),
                Arguments.of("IBAN compact valid mod-97",
                        "TR330006100519786457841326",
                        "TR33****1326",
                        Map.of("iban", 1)),
                Arguments.of("TCKN valid checksum",
                        "10000000146",
                        "10*******46",
                        Map.of("tr_id", 1)),
                Arguments.of("TCKN valid checksum with negative mod intermediate",
                        "19090909018",
                        "19*******18",
                        Map.of("tr_id", 1)),
                Arguments.of("multiple PII types in one record",
                        "email: one@example.com, phone: +90 532 000 00 01, iban: TR330006100519786457841326",
                        "email: o***@example.com, phone: +90 *** *** ** 01, iban: TR33****1326",
                        Map.of("email", 1, "phone", 1, "iban", 1)));
    }

    @ParameterizedTest(name = "not masked: {0}")
    @ValueSource(strings = {
            "4111 1111 1111 1112",
            "4111-1111-1111-1112",
            "0000 0000 0000 0000",
            "TR34 0006 1005 1978 6457 8413 26",
            "TR330006100519786457841327",
            "12345678901",
            "01000000146",
            "100000001469",
            "5000",
            "49.90",
            "ACC-9",
            "2026-12-18",
            "2026-12-18T04:06:39Z",
            "2026-12-18T04:06:39+03:00",
            "550e8400-e29b-41d4-a716-446655440000",
            "12345678-1234-4123-8123-123456789012",
            "+1234567",
            "+1234567890123456",
            "0532123456",
            "053212345678",
            "2026-12-17.test@0123456789ab",
            "foo..bar@example.com",
            "Ticket T-1001: charged 49.90 twice, refund ACC-9 amount 5000"
    })
    void doesNotMaskNonPiiOrInvalidChecksums(String input) {
        MaskedText result = PARTIAL_MASKER.mask(input);

        assertThat(result.masked()).isFalse();
        assertThat(result.text()).isSameAs(input);
        assertThat(result.counts()).isEmpty();
    }

    @Test
    void fullModeRedactsEveryBuiltInType() {
        String input = "email=one@example.com phone=+90 532 000 00 01 card=4111 1111 1111 1111 "
                + "iban=TR33 0006 1005 1978 6457 8413 26 tckn=10000000146";

        MaskedText result = FULL_MASKER.mask(input);

        assertThat(result.text()).isEqualTo(
                "email=[REDACTED:email] phone=[REDACTED:phone] card=[REDACTED:card] "
                        + "iban=[REDACTED:iban] tckn=[REDACTED:tr_id]");
        assertThat(result.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "email", 1,
                "phone", 1,
                "card", 1,
                "iban", 1,
                "tr_id", 1));
    }

    @Test
    void customDetectorRedactsInBothModesAndDoesNotReMaskAlreadyMaskedSpans() {
        PiiMasker partialWithCustom = new PiiMasker(new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                PiiProperties.DEFAULT_TOOLS,
                Map.of("employee_id", "EMP-[0-9]{6}", "domain_match", "example\\.com", "redacted_word", "REDACTED")));
        PiiMasker fullWithCustom = new PiiMasker(new PiiProperties(
                true,
                PiiMaskMode.FULL,
                PiiProperties.BUILT_IN_DETECTORS,
                PiiProperties.DEFAULT_TOOLS,
                Map.of("employee_id", "EMP-[0-9]{6}")));

        MaskedText partial = partialWithCustom.mask("emp=EMP-123456 email=one@example.com");
        assertThat(partial.text()).isEqualTo("emp=[REDACTED:employee_id] email=o***@example.com");
        assertThat(partial.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "employee_id", 1,
                "email", 1));

        MaskedText full = fullWithCustom.mask("emp=EMP-654321 email=one@example.com");
        assertThat(full.text()).isEqualTo("emp=[REDACTED:employee_id] email=[REDACTED:email]");
        assertThat(full.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "employee_id", 1,
                "email", 1));
    }

    @Test
    void nestedJsonMaskingKeepsKeysAndNonStringValuesAndCountsMatches() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("one@example.com", "contact one@example.com and billing@corp.example");
        nested.put("amount", 5000);
        nested.put("active", true);
        nested.put("note", null);

        List<Object> items = new ArrayList<>();
        items.add("card 4111 1111 1111 1111");
        items.add(49.90);
        items.add(null);
        items.add(Map.of("iban", "TR330006100519786457841326", "tckn", "10000000146"));
        nested.put("items", items);

        MaskedJson result = PARTIAL_MASKER.maskJson(nested);

        assertThat(result.masked()).isTrue();
        assertThat(result.counts()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "email", 2,
                "card", 1,
                "iban", 1,
                "tr_id", 1));

        @SuppressWarnings("unchecked")
        Map<String, Object> copy = (Map<String, Object>) result.value();
        assertThat(copy).isNotSameAs(nested);
        // Keys remain untouched even when they look like PII.
        assertThat(copy).containsKey("one@example.com");
        assertThat(copy.get("one@example.com")).isEqualTo("contact o***@example.com and b***@corp.example");
        assertThat(copy.get("amount")).isEqualTo(5000);
        assertThat(copy.get("active")).isEqualTo(true);
        assertThat(copy.get("note")).isNull();

        @SuppressWarnings("unchecked")
        List<Object> maskedItems = (List<Object>) copy.get("items");
        assertThat(maskedItems).isNotSameAs(items);
        assertThat(maskedItems.get(0)).isEqualTo("card **** 1111");
        assertThat(maskedItems.get(1)).isEqualTo(49.90);
        assertThat(maskedItems.get(2)).isNull();
        assertThat(maskedItems.get(3)).isEqualTo(Map.of("iban", "TR33****1326", "tckn", "10*******46"));

        // Original structure is not mutated.
        assertThat(nested.get("one@example.com")).isEqualTo("contact one@example.com and billing@corp.example");
    }

    @Test
    void callToolResultMaskReturnsSameInstanceWhenNothingMatches() {
        McpSchema.CallToolResult original = McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder("ACC-1 balance: 1500.00").build())
                .structuredContent(Map.of("accountId", "ACC-1", "balance", 1500.00))
                .isError(false)
                .build();

        McpSchema.CallToolResult masked = PARTIAL_MASKER.mask(original);

        assertThat(masked).isSameAs(original);
    }

    @Test
    void callToolResultMaskMasksTextAndStructuredContentAndPreservesIsError() {
        McpSchema.CallToolResult original = McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder("Customer one@example.com").build())
                .structuredContent(Map.of("phone", "+90 532 000 00 01", "count", 3))
                .isError(true)
                .build();

        MaskedToolResult maskedResult = PARTIAL_MASKER.maskResult(original);
        McpSchema.CallToolResult masked = maskedResult.result();

        assertThat(masked).isNotSameAs(original);
        assertThat(masked.isError()).isTrue();
        assertThat(((McpSchema.TextContent) masked.content().getFirst()).text()).isEqualTo("Customer o***@example.com");
        assertThat(masked.structuredContent()).isEqualTo(Map.of("phone", "+90 *** *** ** 01", "count", 3));
        assertThat(maskedResult.counts()).containsExactlyInAnyOrderEntriesOf(Map.of("email", 1, "phone", 1));
    }

    @Test
    void toolFilterAndDisabledStateControlMasking() {
        PiiMasker paymentsOnly = new PiiMasker(new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                Set.of("email"),
                List.of("payments.*"),
                Map.of()));

        assertThat(paymentsOnly.appliesTo("payments.refund_payment")).isTrue();
        assertThat(paymentsOnly.appliesTo("db.read_customer")).isFalse();
        assertThat(paymentsOnly.appliesTo(null)).isFalse();

        PiiMasker disabled = PiiMasker.disabled();
        assertThat(disabled.isEnabled()).isFalse();
        assertThat(disabled.appliesTo("payments.refund_payment")).isFalse();
        assertThat(disabled.mask("one@example.com").text()).isEqualTo("one@example.com");
    }
}
