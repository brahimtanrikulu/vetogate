package dev.vetogate.gateway.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalStatus;
import dev.vetogate.gateway.approval.ExecutionState;
import dev.vetogate.gateway.pii.PiiMaskMode;
import dev.vetogate.gateway.pii.PiiMasker;
import dev.vetogate.gateway.pii.PiiProperties;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests verifying PII masking in Slack pending approval messages.
 */
class SlackPiiMaskingTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void pendingMessageMasksArgumentsWhenPiiEnabledAndToolMatches() {
        SlackProperties slackProps = new SlackProperties(
                true,
                "xoxb-test-token",
                "test-signing-secret",
                "C123456",
                SlackProperties.DEFAULT_API_BASE_URL,
                Duration.ofMinutes(5),
                true,
                Map.of("U024BE7LH", "mehmet"));
        ApprovalProperties approvalProps = new ApprovalProperties(
                Duration.ofMinutes(15),
                Duration.ofSeconds(30),
                Duration.ofSeconds(30),
                "http://localhost:8080/approvals",
                null,
                null);
        PiiMasker masker = new PiiMasker(new PiiProperties(
                true,
                PiiMaskMode.PARTIAL,
                PiiProperties.BUILT_IN_DETECTORS,
                List.of("payments.*"),
                Map.of()));
        SlackApprovalNotifier notifier = new SlackApprovalNotifier(
                slackProps, approvalProps, new SlackClient(slackProps, JSON), JSON, masker);

        Approval matching = pendingApproval("payments.refund_payment",
                Map.of("email", "one@example.com", "iban", "TR330006100519786457841326", "amount", 5000));
        String renderedMatching = JSON.writeValueAsString(notifier.buildPendingMessage(matching));

        assertThat(renderedMatching)
                .contains("o***@example.com")
                .contains("TR33****1326")
                .doesNotContain("one@example.com")
                .doesNotContain("TR330006100519786457841326");

        Approval excluded = pendingApproval("db.read_customer",
                Map.of("email", "one@example.com"));
        String renderedExcluded = JSON.writeValueAsString(notifier.buildPendingMessage(excluded));

        assertThat(renderedExcluded).contains("one@example.com");
    }

    private static Approval pendingApproval(String tool, Map<String, Object> arguments) {
        Instant now = Instant.parse("2026-12-18T00:00:00Z");
        return new Approval(
                UUID.randomUUID(),
                tool,
                "payments",
                "refund_payment",
                arguments,
                "test-agent",
                "ayse",
                "session-1",
                "corr-1",
                "2026-12-17.test@abcdef012345",
                "high-value-refund",
                ApprovalStatus.PENDING,
                now,
                now.plusSeconds(900),
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);
    }
}
