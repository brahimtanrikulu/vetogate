package dev.vetogate.gateway.slack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.PendingApprovalNotifier;
import dev.vetogate.gateway.pii.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Posts a Block Kit approval request with Approve and Reject buttons to Slack whenever a new
 * {@code PENDING} approval is created.
 * <p>
 * Delivery is asynchronous and failure-tolerant; tool arguments are omitted unless
 * {@code vetogate.slack.include-arguments=true}.
 */
@Component
@ConditionalOnProperty(prefix = "vetogate.slack", name = "enabled", havingValue = "true")
public class SlackApprovalNotifier implements PendingApprovalNotifier {

    /** Slack Block Kit {@code action_id} for approving a pending call. */
    public static final String ACTION_APPROVE = "vetogate_approve";

    /** Slack Block Kit {@code action_id} for rejecting a pending call. */
    public static final String ACTION_REJECT = "vetogate_reject";

    /** Slack Block Kit {@code action_id} for the external link button to Vetogate UI. */
    public static final String ACTION_OPEN = "vetogate_open";

    static final int MAX_ARGUMENTS_CHARS = 2_500;

    private static final int MAX_HEADER_CHARS = 150;

    private static final Logger log = LoggerFactory.getLogger(SlackApprovalNotifier.class);

    private final SlackProperties slackProperties;

    private final ApprovalProperties approvalProperties;

    private final SlackClient slackClient;

    private final JsonMapper jsonMapper;

    private final PiiMasker piiMasker;

    @Autowired
    public SlackApprovalNotifier(
            SlackProperties slackProperties,
            ApprovalProperties approvalProperties,
            SlackClient slackClient,
            JsonMapper jsonMapper,
            PiiMasker piiMasker) {
        this.slackProperties = Objects.requireNonNull(slackProperties, "slackProperties");
        this.approvalProperties = Objects.requireNonNull(approvalProperties, "approvalProperties");
        this.slackClient = Objects.requireNonNull(slackClient, "slackClient");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.piiMasker = Objects.requireNonNull(piiMasker, "piiMasker");
    }

    public SlackApprovalNotifier(
            SlackProperties slackProperties,
            ApprovalProperties approvalProperties,
            SlackClient slackClient,
            JsonMapper jsonMapper) {
        this(slackProperties, approvalProperties, slackClient, jsonMapper, PiiMasker.disabled());
    }

    @Override
    public void notifyPending(Approval approval) {
        Objects.requireNonNull(approval, "approval");
        try {
            Map<String, Object> message = buildPendingMessage(approval);
            slackClient.postMessageAsync(message);
        }
        catch (RuntimeException e) {
            log.warn("Failed to queue Slack approval notification: approval_id={} error={}",
                    approval.id(), e.toString());
        }
    }

    /** Builds the Slack {@code chat.postMessage} Block Kit payload for a pending approval. */
    Map<String, Object> buildPendingMessage(Approval approval) {
        String fallbackText = "Approval needed: " + approval.tool();

        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(headerBlock(fallbackText));
        blocks.add(fieldsSection(List.of(
                mrkdwnField("Tool", approval.tool()),
                mrkdwnField("Agent", approval.agentId()),
                mrkdwnField("On behalf of", nonBlankOrDash(approval.onBehalfOf())),
                mrkdwnField("Rule", nonBlankOrDash(approval.ruleId())),
                mrkdwnField("Policy version", approval.policyVersion()),
                mrkdwnField("Expires at", approval.expiresAt().toString()))));

        if (slackProperties.includeArguments()) {
            Map<String, Object> displayArgs = piiMasker.appliesTo(approval.tool())
                    ? piiMasker.maskArguments(approval.arguments())
                    : approval.arguments();
            String argsJson = jsonMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(displayArgs);
            String escapedArgs = escapeMrkdwn(argsJson).replace("```", "` ` `");
            String truncatedArgs = truncate(escapedArgs, MAX_ARGUMENTS_CHARS);
            blocks.add(mrkdwnSection("*Arguments:*\n```" + truncatedArgs + "```"));
        }

        String approvalId = approval.id().toString();
        String approvalUrl = approvalProperties.approvalUrl(approval.id());
        blocks.add(actionsBlock(List.of(
                actionButton("Approve", "primary", ACTION_APPROVE, approvalId),
                actionButton("Reject", "danger", ACTION_REJECT, approvalId),
                linkButton("Open in Vetogate", ACTION_OPEN, approvalUrl))));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("channel", slackProperties.channel());
        payload.put("text", fallbackText);
        payload.put("blocks", blocks);
        return payload;
    }

    /** Escapes {@code &}, {@code <}, and {@code >} for safe rendering in Slack {@code mrkdwn}. */
    static String escapeMrkdwn(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value == null ? "" : value;
        }
        if (maxLength <= 3) {
            return value.substring(0, maxLength);
        }
        return value.substring(0, maxLength - 3) + "...";
    }

    static Map<String, Object> headerBlock(String text) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "header");
        block.put("text", plainText(truncate(text, MAX_HEADER_CHARS)));
        return block;
    }

    static Map<String, Object> fieldsSection(List<Map<String, Object>> fields) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "section");
        block.put("fields", fields);
        return block;
    }

    static Map<String, Object> mrkdwnSection(String text) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "section");
        block.put("text", mrkdwnText(text));
        return block;
    }

    static Map<String, Object> mrkdwnField(String label, String value) {
        return mrkdwnText("*" + label + ":*\n" + escapeMrkdwn(value));
    }

    static Map<String, Object> mrkdwnText(String text) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("type", "mrkdwn");
        obj.put("text", text);
        return obj;
    }

    static Map<String, Object> plainText(String text) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("type", "plain_text");
        obj.put("text", text);
        return obj;
    }

    private static Map<String, Object> actionsBlock(List<Map<String, Object>> elements) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "actions");
        block.put("elements", elements);
        return block;
    }

    private static Map<String, Object> actionButton(String label, String style, String actionId, String value) {
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("type", "button");
        button.put("text", plainText(label));
        button.put("style", style);
        button.put("action_id", actionId);
        button.put("value", value);
        return button;
    }

    private static Map<String, Object> linkButton(String label, String actionId, String url) {
        Map<String, Object> button = new LinkedHashMap<>();
        button.put("type", "button");
        button.put("text", plainText(label));
        button.put("action_id", actionId);
        button.put("url", url);
        return button;
    }

    static String nonBlankOrDash(String value) {
        return (value == null || value.isBlank()) ? "-" : value;
    }
}
