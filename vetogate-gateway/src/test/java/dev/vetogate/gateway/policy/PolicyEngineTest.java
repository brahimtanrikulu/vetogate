package dev.vetogate.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;

import dev.vetogate.gateway.security.CallerContext;
import io.modelcontextprotocol.modern.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/** Table-driven unit tests for the policy decision engine. */
class PolicyEngineTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final McpSchema.ToolAnnotations DESTRUCTIVE = annotations("{\"destructiveHint\":true}");

    private static final McpSchema.ToolAnnotations READ_ONLY = annotations("{\"readOnlyHint\":true}");

    private static final String TEST_YAML = """
            version: "2026-12-17.test"
            rules:
              - id: read-only
                description: "Read-only tools"
                tools: ["payments.get_balance", "db.read_?"]
                agents: ["agent-*"]
                users: ["*"]
                effect: allow
                risk: LOW

              - id: user-scoped
                tools: ["hr.view_salary"]
                users: ["ayse", "admin-*"]
                effect: allow
                risk: MEDIUM

              - id: refund-high
                tools: ["payments.refund"]
                when:
                  - arg: amount
                    op: gt
                    value: 1000
                effect: allow
                risk: HIGH

              - id: refund-medium
                tools: ["payments.refund"]
                when:
                  - arg: amount
                    op: gte
                    value: 100
                  - arg: amount
                    op: lte
                    value: 1000
                effect: allow
                risk: MEDIUM

              - id: refund-low
                tools: ["payments.refund"]
                when:
                  - arg: amount
                    op: lt
                    value: 100
                effect: allow
                risk: LOW

              - id: tx-blocked-country
                tools: ["tx.send"]
                when:
                  - arg: country
                    op: eq
                    value: "KP"
                effect: deny

              - id: tx-allowed
                tools: ["tx.send"]
                when:
                  - arg: currency
                    op: in
                    value: ["TRY", "EUR"]
                  - arg: status
                    op: ne
                    value: "frozen"
                  - arg: channel
                    op: not_in
                    value: ["dark", "anon"]
                  - arg: dryRun
                    op: eq
                    value: false
                effect: allow
                risk: MEDIUM

              - id: account-pattern
                tools: ["acct.lookup"]
                when:
                  - arg: code
                    op: matches
                    value: "ACC-[0-9]{4}"
                effect: allow
                risk: LOW

              - id: fetch-allowed
                tools: ["web.fetch"]
                when:
                  - arg: url
                    op: url_host_in
                    value: ["api.allowed.com", "*.sub.allowed.org"]
                effect: allow
                risk: LOW

              - id: fetch-deny
                tools: ["web.fetch"]
                effect: deny

              - id: ops-default-risk
                tools: ["ops.run"]
                effect: allow

              - id: delete-deny
                tools: ["db.delete_*"]
                effect: deny

              - id: cond-deny-only
                tools: ["secret.op"]
                when:
                  - arg: flag
                    op: eq
                    value: true
                effect: deny

              - id: cond-deny-first
                tools: ["mixed.op"]
                when:
                  - arg: mode
                    op: eq
                    value: "danger"
                effect: deny

              - id: allow-after-cond-deny
                tools: ["mixed.op"]
                effect: allow
                risk: LOW

              - id: uncond-deny-first
                tools: ["blocked.op"]
                effect: deny

              - id: allow-after-uncond-deny
                tools: ["blocked.op"]
                effect: allow
                risk: LOW
            """;

    private static final PolicyEngine ENGINE = new PolicyEngine(PolicyLoader.load(TEST_YAML));

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisionCases")
    void evaluatesDecisionsAccordingToPolicy(
            String caseName,
            CallerContext caller,
            String tool,
            Map<String, Object> args,
            McpSchema.ToolAnnotations annotations,
            Risk pinFloor,
            Effect expectedEffect,
            Risk expectedRisk,
            String expectedRuleId,
            String expectedReasonFragment) {
        Decision decision = ENGINE.evaluate(caller, tool, args, annotations, pinFloor);

        assertThat(decision.effect()).as(caseName).isEqualTo(expectedEffect);
        assertThat(decision.risk()).as(caseName).isEqualTo(expectedRisk);
        assertThat(decision.ruleId()).as(caseName).isEqualTo(expectedRuleId);
        assertThat(decision.policyVersion()).matches("2026-12-17\\.test@[0-9a-f]{12}");
        if (expectedReasonFragment != null) {
            assertThat(decision.reason()).as(caseName).contains(expectedReasonFragment);
        }
    }

    static Stream<Arguments> decisionCases() {
        CallerContext agent1Ayse = caller("agent-1", "ayse");
        CallerContext agent1NullUser = caller("agent-1", null);
        CallerContext agent1Admin = caller("agent-1", "admin-42");
        CallerContext otherAgent = caller("other-bot", "ayse");

        return Stream.of(
                // Deny-by-default
                Arguments.of("no matching rule -> deny-by-default",
                        agent1Ayse, "unknown.tool", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),

                // read-only: glob (*, ?), case sensitivity, null onBehalfOf
                Arguments.of("read-only exact tool name matches",
                        agent1Ayse, "payments.get_balance", Map.of(), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "read-only", null),
                Arguments.of("read-only ? single-character glob matches",
                        agent1NullUser, "db.read_1", Map.of(), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "read-only", null),
                Arguments.of("read-only ? does not match multiple characters",
                        agent1Ayse, "db.read_10", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("read-only is case-sensitive",
                        agent1Ayse, "payments.Get_Balance", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("read-only denied when agent glob does not match",
                        otherAgent, "payments.get_balance", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),

                // user-scoped: user glob and null onBehalfOf
                Arguments.of("user-scoped exact user matches",
                        agent1Ayse, "hr.view_salary", Map.of(), null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "user-scoped", null),
                Arguments.of("user-scoped glob user matches",
                        agent1Admin, "hr.view_salary", Map.of(), null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "user-scoped", null),
                Arguments.of("user-scoped null onBehalfOf only matches *",
                        agent1NullUser, "hr.view_salary", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("user-scoped unauthorized user is denied",
                        caller("agent-1", "mehmet"), "hr.view_salary", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),

                // refund: gt, gte, lt, lte boundaries, first-match-wins, type/missing arg fail-closed
                Arguments.of("refund amount 1000.01 > 1000 -> HIGH",
                        agent1Ayse, "payments.refund", Map.of("amount", 1000.01), null, Risk.LOW,
                        Effect.ALLOW, Risk.HIGH, "refund-high", null),
                Arguments.of("refund amount 1000 == 1000 -> MEDIUM (boundary)",
                        agent1Ayse, "payments.refund", Map.of("amount", 1000), null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "refund-medium", null),
                Arguments.of("refund amount 100 == 100 -> MEDIUM (boundary)",
                        agent1Ayse, "payments.refund", Map.of("amount", 100), null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "refund-medium", null),
                Arguments.of("refund amount 99.99 < 100 -> LOW (boundary)",
                        agent1Ayse, "payments.refund", Map.of("amount", 99.99), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "refund-low", null),
                Arguments.of("refund amount String \"5000\" -> unevaluable DENY",
                        agent1Ayse, "payments.refund", Map.of("amount", "5000"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "refund-high", "Condition could not be evaluated: amount"),
                Arguments.of("refund amount missing -> unevaluable DENY",
                        agent1Ayse, "payments.refund", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "refund-high", "Condition could not be evaluated: amount"),
                Arguments.of("refund args null -> unevaluable DENY",
                        agent1Ayse, "payments.refund", null, null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "refund-high", "Condition could not be evaluated: amount"),

                // eq, ne, in, not_in
                Arguments.of("tx-blocked-country eq KP -> DENY",
                        agent1Ayse, "tx.send", Map.of("country", "KP"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "tx-blocked-country", null),
                Arguments.of("tx-allowed all eq/ne/in/not_in conditions match -> ALLOW MEDIUM",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", "TRY", "status", "active", "channel", "web", "dryRun", false),
                        null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "tx-allowed", null),
                Arguments.of("tx-allowed in wrong value -> DENY",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", "USD", "status", "active", "channel", "web", "dryRun", false),
                        null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("tx-allowed ne frozen -> DENY",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", "EUR", "status", "frozen", "channel", "web", "dryRun", false),
                        null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("tx-allowed not_in forbidden channel -> DENY",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", "EUR", "status", "active", "channel", "dark", "dryRun", false),
                        null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("tx-allowed dryRun string instead of boolean -> unevaluable DENY",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", "EUR", "status", "active", "channel", "web", "dryRun", "false"),
                        null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "tx-allowed", "Condition could not be evaluated: dryRun"),
                Arguments.of("tx-allowed in type mismatch (number vs string) -> unevaluable DENY",
                        agent1Ayse, "tx.send",
                        Map.of("country", "TR", "currency", 949, "status", "active", "channel", "web", "dryRun", false),
                        null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "tx-allowed", "Condition could not be evaluated: currency"),

                // matches
                Arguments.of("matches full string match -> ALLOW LOW",
                        agent1Ayse, "acct.lookup", Map.of("code", "ACC-1234"), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "account-pattern", null),
                Arguments.of("matches partial match is denied",
                        agent1Ayse, "acct.lookup", Map.of("code", "prefix-ACC-1234"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, null, "deny-by-default"),
                Arguments.of("matches numeric value -> unevaluable DENY",
                        agent1Ayse, "acct.lookup", Map.of("code", 1234), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "account-pattern", "Condition could not be evaluated: code"),

                // url_host_in (SSRF allowlist)
                Arguments.of("url_host_in exact allowed host -> ALLOW LOW",
                        agent1Ayse, "web.fetch", Map.of("url", "https://api.allowed.com/v1/data"), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "fetch-allowed", null),
                Arguments.of("url_host_in uppercase host matches lowercase pattern",
                        agent1Ayse, "web.fetch", Map.of("url", "HTTPS://API.ALLOWED.COM/v1"), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "fetch-allowed", null),
                Arguments.of("url_host_in *. subdomain matches",
                        agent1Ayse, "web.fetch", Map.of("url", "https://report.sub.allowed.org/x"), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "fetch-allowed", null),
                Arguments.of("url_host_in *. apex domain does not match -> fetch-deny",
                        agent1Ayse, "web.fetch", Map.of("url", "https://sub.allowed.org/x"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-deny", null),
                Arguments.of("url_host_in spoofed suffix does not match -> fetch-deny",
                        agent1Ayse, "web.fetch", Map.of("url", "https://fakesub.allowed.org/x"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-deny", null),
                Arguments.of("url_host_in disallowed host -> fetch-deny",
                        agent1Ayse, "web.fetch", Map.of("url", "https://evil.example/steal"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-deny", null),
                Arguments.of("url_host_in file:// scheme -> unevaluable DENY",
                        agent1Ayse, "web.fetch", Map.of("url", "file:///etc/passwd"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-allowed", "Condition could not be evaluated: url"),
                Arguments.of("url_host_in userinfo (user@host) -> unevaluable DENY",
                        agent1Ayse, "web.fetch", Map.of("url", "http://user@api.allowed.com/v1"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-allowed", "Condition could not be evaluated: url"),
                Arguments.of("url_host_in malformed URL -> unevaluable DENY",
                        agent1Ayse, "web.fetch", Map.of("url", "http://broken url"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-allowed", "Condition could not be evaluated: url"),
                Arguments.of("url_host_in empty host -> unevaluable DENY",
                        agent1Ayse, "web.fetch", Map.of("url", "http:///path"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "fetch-allowed", "Condition could not be evaluated: url"),

                // Annotation & YAML precedence & pinFloor
                Arguments.of("no explicit risk, no annotations -> defaults to MEDIUM",
                        agent1Ayse, "ops.run", Map.of(), null, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "ops-default-risk", null),
                Arguments.of("no explicit risk, destructiveHint=true -> HIGH",
                        agent1Ayse, "ops.run", Map.of(), DESTRUCTIVE, Risk.LOW,
                        Effect.ALLOW, Risk.HIGH, "ops-default-risk", null),
                Arguments.of("no explicit risk, readOnlyHint=true does not lower risk -> MEDIUM",
                        agent1Ayse, "ops.run", Map.of(), READ_ONLY, Risk.LOW,
                        Effect.ALLOW, Risk.MEDIUM, "ops-default-risk", null),
                Arguments.of("YAML risk=LOW ignores destructiveHint=true -> LOW",
                        agent1Ayse, "payments.get_balance", Map.of(), DESTRUCTIVE, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "read-only", null),
                Arguments.of("pinFloor=HIGH elevates LOW risk to HIGH",
                        agent1Ayse, "payments.get_balance", Map.of(), READ_ONLY, Risk.HIGH,
                        Effect.ALLOW, Risk.HIGH, "read-only", null),
                Arguments.of("pinFloor=HIGH elevates MEDIUM risk to HIGH",
                        agent1Ayse, "ops.run", Map.of(), null, Risk.HIGH,
                        Effect.ALLOW, Risk.HIGH, "ops-default-risk", null),

                // delete-deny, mixed.op, blocked.op
                Arguments.of("delete-deny unconditional deny",
                        agent1Ayse, "db.delete_customer", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "delete-deny", null),
                Arguments.of("mixed.op danger -> conditional deny",
                        agent1Ayse, "mixed.op", Map.of("mode", "danger"), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "cond-deny-first", null),
                Arguments.of("mixed.op safe -> subsequent allow rule wins",
                        agent1Ayse, "mixed.op", Map.of("mode", "safe"), null, Risk.LOW,
                        Effect.ALLOW, Risk.LOW, "allow-after-cond-deny", null),
                Arguments.of("blocked.op first matching unconditional deny wins",
                        agent1Ayse, "blocked.op", Map.of(), null, Risk.LOW,
                        Effect.DENY, Risk.HIGH, "uncond-deny-first", null));
    }

    @ParameterizedTest(name = "isVisible({0}, {1}, {2}) == {3}")
    @CsvSource(nullValues = "NULL", value = {
            "agent-1, ayse, payments.get_balance, true",
            "other-bot, ayse, payments.get_balance, false",
            "agent-1, NULL, payments.get_balance, true",
            "agent-1, ayse, hr.view_salary, true",
            "agent-1, NULL, hr.view_salary, false",
            "agent-1, ayse, payments.refund, true",
            "agent-1, ayse, web.fetch, true",
            "agent-1, ayse, db.delete_customer, false",
            "agent-1, ayse, secret.op, false",
            "agent-1, ayse, mixed.op, true",
            "agent-1, ayse, blocked.op, false",
            "agent-1, ayse, unknown.tool, false"
    })
    void visibilityFollowsAllRuleBranches(String agentId, String onBehalfOf, String toolName, boolean expected) {
        assertThat(ENGINE.isVisible(caller(agentId, onBehalfOf), toolName)).isEqualTo(expected);
    }

    @Test
    void policyVersionIncludesVersionAnd12CharSha256Prefix() {
        Policy policy1 = PolicyLoader.load(TEST_YAML);
        Policy policy2 = PolicyLoader.load(TEST_YAML + "\n# different content");

        assertThat(policy1.policyVersion()).matches("2026-12-17\\.test@[0-9a-f]{12}");
        assertThat(policy2.policyVersion()).matches("2026-12-17\\.test@[0-9a-f]{12}");
        assertThat(policy1.policyVersion()).isNotEqualTo(policy2.policyVersion());
    }

    private static CallerContext caller(String agentId, String onBehalfOf) {
        return new CallerContext(agentId, onBehalfOf, "session-0001", "corr-0001");
    }

    private static McpSchema.ToolAnnotations annotations(String json) {
        return JSON.readValue(json, McpSchema.ToolAnnotations.class);
    }
}
