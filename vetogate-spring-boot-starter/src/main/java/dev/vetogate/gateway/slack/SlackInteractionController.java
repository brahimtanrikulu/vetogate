package dev.vetogate.gateway.slack;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalConflictException;
import dev.vetogate.gateway.approval.ApprovalNotFoundException;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalService;
import dev.vetogate.gateway.approval.InvalidApprovalRequestException;
import dev.vetogate.gateway.approval.SeparationOfDutiesException;
import dev.vetogate.gateway.tenancy.TenancyProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Slack interactivity endpoint ({@code POST /api/slack/interactions}).
 * <p>
 * Verifies Slack's v0 HMAC-SHA256 signature over the exact raw form-encoded request body, maps
 * the clicking Slack user to a configured Vetogate approver, delegates decisions to
 * {@link ApprovalService}, and sends either a message replacement or an ephemeral error reply
 * through Slack's {@code response_url}.
 */
@RestController
@RequestMapping("/api/slack/interactions")
@ConditionalOnProperty(prefix = "vetogate.slack", name = "enabled", havingValue = "true")
public class SlackInteractionController {

    private static final String BLOCK_ACTIONS_TYPE = "block_actions";

    private static final String NOT_AN_APPROVER_MESSAGE = "You are not an approver in Vetogate.";

    private static final String NOT_AN_APPROVER_FOR_TENANT_MESSAGE = "You are not an approver for this tenant.";

    private static final Logger log = LoggerFactory.getLogger(SlackInteractionController.class);

    private final SlackProperties slackProperties;

    private final ApprovalProperties approvalProperties;

    private final SlackSignatureVerifier signatureVerifier;

    private final SlackClient slackClient;

    private final ApprovalService approvalService;

    private final JsonMapper jsonMapper;

    private final TenancyProperties tenancyProperties;

    @Autowired
    public SlackInteractionController(
            SlackProperties slackProperties,
            ApprovalProperties approvalProperties,
            SlackSignatureVerifier signatureVerifier,
            SlackClient slackClient,
            ApprovalService approvalService,
            JsonMapper jsonMapper,
            TenancyProperties tenancyProperties) {
        this.slackProperties = Objects.requireNonNull(slackProperties, "slackProperties");
        this.approvalProperties = Objects.requireNonNull(approvalProperties, "approvalProperties");
        this.signatureVerifier = Objects.requireNonNull(signatureVerifier, "signatureVerifier");
        this.slackClient = Objects.requireNonNull(slackClient, "slackClient");
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.tenancyProperties = Objects.requireNonNull(tenancyProperties, "tenancyProperties");
    }

    public SlackInteractionController(
            SlackProperties slackProperties,
            ApprovalProperties approvalProperties,
            SlackSignatureVerifier signatureVerifier,
            SlackClient slackClient,
            ApprovalService approvalService,
            JsonMapper jsonMapper) {
        this(slackProperties, approvalProperties, signatureVerifier, slackClient, approvalService, jsonMapper,
                TenancyProperties.disabled());
    }

    /** Handles signed Slack Block Kit button interactions. */
    @PostMapping(consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Void> handleInteraction(
            @RequestHeader(value = SlackSignatureVerifier.TIMESTAMP_HEADER, required = false) String timestamp,
            @RequestHeader(value = SlackSignatureVerifier.SIGNATURE_HEADER, required = false) String signature,
            @RequestBody(required = false) byte[] rawBody) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        if (!signatureVerifier.verify(timestamp, signature, body)) {
            log.warn("Rejected Slack interaction with invalid or missing signature");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String payloadJson = extractFormField(new String(body, StandardCharsets.UTF_8), "payload");
        if (payloadJson == null || payloadJson.isBlank()) {
            log.warn("Ignoring Slack interaction without payload form field");
            return ResponseEntity.ok().build();
        }

        JsonNode root;
        try {
            root = jsonMapper.readTree(payloadJson);
        }
        catch (RuntimeException e) {
            log.warn("Ignoring Slack interaction with unreadable JSON payload: error={}", e.toString());
            return ResponseEntity.ok().build();
        }

        String type = root.path("type").asString("");
        if (!BLOCK_ACTIONS_TYPE.equals(type)) {
            log.debug("Ignoring Slack interaction of unsupported type: type={}", type);
            return ResponseEntity.ok().build();
        }

        JsonNode actions = root.get("actions");
        if (actions == null || !actions.isArray() || actions.isEmpty()) {
            log.debug("Ignoring Slack block_actions payload with no actions");
            return ResponseEntity.ok().build();
        }

        JsonNode action = actions.get(0);
        String actionId = action.path("action_id").asString("");
        boolean isApprove = SlackApprovalNotifier.ACTION_APPROVE.equals(actionId);
        boolean isReject = SlackApprovalNotifier.ACTION_REJECT.equals(actionId);
        if (!isApprove && !isReject) {
            log.debug("Ignoring unrecognized Slack action_id: action_id={}", actionId);
            return ResponseEntity.ok().build();
        }

        String value = action.path("value").asString("");
        UUID approvalId;
        try {
            approvalId = UUID.fromString(value.trim());
        }
        catch (IllegalArgumentException e) {
            log.warn("Ignoring Slack interaction with invalid approval UUID: action_id={}", actionId);
            return ResponseEntity.ok().build();
        }

        String responseUrl = root.path("response_url").asString("");
        String slackUserId = root.path("user").path("id").asString("");

        Optional<SlackProperties.ApproverBinding> approverOpt = slackProperties.resolveApproverBinding(slackUserId);
        if (approverOpt.isEmpty()) {
            log.info("Denied Slack approval action from unmapped user: slack_user={} approval_id={}",
                    slackUserId, approvalId);
            sendEphemeral(responseUrl, NOT_AN_APPROVER_MESSAGE);
            return ResponseEntity.ok().build();
        }

        SlackProperties.ApproverBinding binding = approverOpt.get();
        String approverName = binding.approver();
        String approverTenant = binding.tenantId();
        String reason = "Decided in Slack by " + slackUserId;

        if (tenancyProperties.enabled()) {
            if (approverTenant == null || approverName.isEmpty()) {
                log.info("Denied Slack approval action without tenant binding: slack_user={} approval_id={}",
                        slackUserId, approvalId);
                sendEphemeral(responseUrl, NOT_AN_APPROVER_FOR_TENANT_MESSAGE);
                return ResponseEntity.ok().build();
            }
            Optional<Approval> target = approvalService.findOptional(approvalId);
            if (target.isEmpty()) {
                sendEphemeral(responseUrl, new ApprovalNotFoundException(approvalId).getMessage());
                return ResponseEntity.ok().build();
            }
            if (!approverTenant.equals(target.get().tenantId())) {
                log.info("Denied Slack approval action for mismatched tenant: slack_user={} approver_tenant={} approval_id={}",
                        slackUserId, approverTenant, approvalId);
                sendEphemeral(responseUrl, NOT_AN_APPROVER_FOR_TENANT_MESSAGE);
                return ResponseEntity.ok().build();
            }
            try {
                Approval decided = isApprove
                        ? approvalService.approve(approvalId, approverName, reason, approverTenant)
                        : approvalService.reject(approvalId, approverName, reason, approverTenant);
                sendOutcomeUpdate(responseUrl, decided, isApprove, approverName);
            }
            catch (SeparationOfDutiesException | ApprovalConflictException | ApprovalNotFoundException
                    | InvalidApprovalRequestException e) {
                log.info("Slack approval action rejected: approval_id={} approver={} slack_user={} reason={}",
                        approvalId, approverName, slackUserId, e.getMessage());
                sendEphemeral(responseUrl, e.getMessage());
            }
            return ResponseEntity.ok().build();
        }

        try {
            Approval decided = isApprove
                    ? approvalService.approve(approvalId, approverName, reason)
                    : approvalService.reject(approvalId, approverName, reason);
            sendOutcomeUpdate(responseUrl, decided, isApprove, approverName);
        }
        catch (SeparationOfDutiesException | ApprovalConflictException | ApprovalNotFoundException
                | InvalidApprovalRequestException e) {
            log.info("Slack approval action rejected: approval_id={} approver={} slack_user={} reason={}",
                    approvalId, approverName, slackUserId, e.getMessage());
            sendEphemeral(responseUrl, e.getMessage());
        }

        return ResponseEntity.ok().build();
    }

    private void sendOutcomeUpdate(String responseUrl, Approval decided, boolean approved, String approverName) {
        String outcome = (approved ? "Approved by " : "Rejected by ") + approverName;
        String approvalUrl = approvalProperties.approvalUrl(decided.id());

        Map<String, Object> contextBlock = new LinkedHashMap<>();
        contextBlock.put("type", "context");
        contextBlock.put("elements", List.of(SlackApprovalNotifier.mrkdwnText(
                SlackApprovalNotifier.escapeMrkdwn(outcome) + " · <" + approvalUrl + "|Open in Vetogate>")));

        List<Map<String, Object>> blocks = List.of(
                SlackApprovalNotifier.headerBlock(outcome),
                SlackApprovalNotifier.fieldsSection(List.of(
                        SlackApprovalNotifier.mrkdwnField("Tool", decided.tool()),
                        SlackApprovalNotifier.mrkdwnField("Agent", decided.agentId()),
                        SlackApprovalNotifier.mrkdwnField("On behalf of",
                                SlackApprovalNotifier.nonBlankOrDash(decided.onBehalfOf())),
                        SlackApprovalNotifier.mrkdwnField("Status", decided.status().name()),
                        SlackApprovalNotifier.mrkdwnField("Decided by", approverName),
                        SlackApprovalNotifier.mrkdwnField("Rule",
                                SlackApprovalNotifier.nonBlankOrDash(decided.ruleId())))),
                contextBlock);

        Map<String, Object> update = new LinkedHashMap<>();
        update.put("replace_original", true);
        update.put("text", outcome + " (" + decided.tool() + ")");
        update.put("blocks", blocks);
        slackClient.postResponseAsync(responseUrl, update);
    }

    private void sendEphemeral(String responseUrl, String message) {
        String safeMessage = (message == null || message.isBlank()) ? "Action could not be completed." : message;
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("response_type", "ephemeral");
        reply.put("replace_original", false);
        reply.put("text", SlackApprovalNotifier.escapeMrkdwn(safeMessage));
        slackClient.postResponseAsync(responseUrl, reply);
    }

    static String extractFormField(String formBody, String fieldName) {
        if (formBody == null || formBody.isEmpty()) {
            return null;
        }
        String[] pairs = formBody.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String rawValue = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
                if (fieldName.equals(key)) {
                    return URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
                }
            }
            catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }
}
