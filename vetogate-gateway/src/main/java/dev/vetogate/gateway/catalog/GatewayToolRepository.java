package dev.vetogate.gateway.catalog;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.approval.Approval;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalService;
import dev.vetogate.gateway.approval.ApprovalStatus;
import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.policy.Effect;
import dev.vetogate.gateway.policy.PolicyEngine;
import dev.vetogate.gateway.policy.Risk;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import io.modelcontextprotocol.modern.server.feature.ToolsPage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.stereotype.Component;

/**
 * Gateway'in araç kataloğu ve tek çağrı noktası.
 * <p>
 * Spring AI'nin varsayılan bellek içi deposunun yerine geçer (o
 * {@code @ConditionalOnMissingBean}). Her {@code tools/list} ve {@code tools/call}
 * çağıranın bağlamıyla ({@link McpRequestContext}) buraya gelir. Kimliği olmayan istek
 * reddedilir; görünürlük ve çağrı kararları {@link PolicyEngine} ile uygulanır.
 * <p>
 * Yüksek riskli ({@link Risk#HIGH}) çağrılar insan onayı akışına ({@link ApprovalService})
 * yönlendirilir. Sanal {@value #CHECK_APPROVAL_TOOL} aracı her doğrulanmış ajanın
 * kataloğunda politika filtresinden muaf olarak yer alır (ADR-002).
 */
@Component
public class GatewayToolRepository implements McpSyncToolRepository {

    public static final String CHECK_APPROVAL_TOOL = "gateway.check_approval";

    private static final long SYNC_WAIT_POLL_MS = 250;

    private static final McpSchema.Tool CHECK_APPROVAL_DEFINITION = JsonMapper.builder().build().readValue("""
            {
              "name": "gateway.check_approval",
              "description": "İnsan onayı bekleyen bir araç çağrısının durumunu sorgular. Onay verilmişse çağrıyı bir kez yürütür ve sonucunu döner.",
              "inputSchema": {
                "type": "object",
                "properties": {
                  "approval_id": { "type": "string" }
                },
                "required": ["approval_id"]
              }
            }
            """, McpSchema.Tool.class);

    private static final Logger log = LoggerFactory.getLogger(GatewayToolRepository.class);

    private final UpstreamToolCatalog catalog;

    private final UpstreamInvoker upstreamInvoker;

    private final PolicyEngine policy;

    private final ApprovalService approvals;

    private final ApprovalProperties approvalProperties;

    public GatewayToolRepository(
            UpstreamToolCatalog catalog,
            UpstreamInvoker upstreamInvoker,
            PolicyEngine policy,
            ApprovalService approvals,
            ApprovalProperties approvalProperties) {
        this.catalog = catalog;
        this.upstreamInvoker = upstreamInvoker;
        this.policy = policy;
        this.approvals = approvals;
        this.approvalProperties = approvalProperties;
    }

    @Override
    public ToolsPage list(McpRequestContext context, String cursor) {
        CallerContext caller = CallerContext.require(context);
        List<McpSchema.Tool> visible = new ArrayList<>();
        for (McpSchema.Tool tool : catalog.all()) {
            if (policy.isVisible(caller, tool.name())) {
                visible.add(tool);
            }
        }
        visible.add(CHECK_APPROVAL_DEFINITION);
        return ToolsPage.of(visible);
    }

    @Override
    public McpSyncTool find(McpRequestContext context, String name) {
        CallerContext caller = CallerContext.require(context);
        if (CHECK_APPROVAL_TOOL.equals(name)) {
            return McpSyncTool.of(CHECK_APPROVAL_DEFINITION,
                    (ctx, request) -> McpSyncResponse.result(handleCheckApproval(CallerContext.require(ctx), request)));
        }
        if (!policy.isVisible(caller, name)) {
            return null;
        }
        return catalog.find(name)
                .map(entry -> McpSyncTool.of(entry.definition(),
                        (ctx, request) -> McpSyncResponse.result(handle(CallerContext.require(ctx), entry, request))))
                .orElse(null);
    }

    /** Politika ve risk kararını uygular; HIGH riskli çağrıları insan onayı akışına sokar. */
    private McpSchema.CallToolOutcome handle(CallerContext caller, UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request) {
        String toolName = entry.definition().name();
        Decision decision = policy.evaluate(caller, toolName, request.arguments(),
                entry.definition().annotations(), entry.pinFloor());
        String ruleLabel = decision.ruleId() == null ? "yok" : decision.ruleId();

        log.info("tools/call {} agent={} on_behalf_of={} session={} correlation={} decision={} risk={} rule={} policy={}",
                toolName, caller.agentId(), caller.onBehalfOf(), caller.sessionId(), caller.correlationId(),
                decision.effect(), decision.risk(), ruleLabel, decision.policyVersion());

        if (decision.effect() == Effect.DENY) {
            log.info("Çağrı politika tarafından reddedildi: tool={} rule={} sebep={} correlation={}",
                    toolName, ruleLabel, decision.reason(), caller.correlationId());
            return errorResult("Politika reddetti (kural: " + ruleLabel
                    + ", sürüm: " + decision.policyVersion() + "). Korelasyon: " + caller.correlationId());
        }
        if (decision.risk() == Risk.HIGH) {
            return handleHighRisk(caller, entry, request, decision);
        }
        if (decision.risk() == Risk.MEDIUM) {
            log.warn("Orta riskli çağrı iletiliyor: tool={} agent={} rule={} correlation={}",
                    toolName, caller.agentId(), ruleLabel, caller.correlationId());
        }
        return upstreamInvoker.forward(caller, entry.upstream(), entry.upstreamName(), request);
    }

    /** HIGH riskli çağrı için PENDING kaydı açar, kısa senkron bekleme yapar, karar gelmezse PENDING döner. */
    private McpSchema.CallToolResult handleHighRisk(
            CallerContext caller,
            UpstreamToolCatalog.Entry entry,
            McpSchema.CallToolRequest request,
            Decision decision) {
        Approval created = approvals.create(caller, entry, request.arguments(), decision);
        Duration syncWait = approvalProperties.syncWait();
        long deadlineNanos = System.nanoTime() + syncWait.toNanos();

        Approval current = created;
        while (System.nanoTime() < deadlineNanos) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(SYNC_WAIT_POLL_MS, remainingMs));
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            current = approvals.findOptional(created.id()).orElse(current);
            if (current.status() == ApprovalStatus.APPROVED) {
                return approvals.executeOnce(current, caller);
            }
            if (current.status() == ApprovalStatus.REJECTED) {
                return rejectedResult(current);
            }
            if (current.status() == ApprovalStatus.EXPIRED) {
                return expiredResult(current);
            }
        }
        return pendingErrorResult(current);
    }

    /** Sanal {@code gateway.check_approval} aracını işler. */
    private McpSchema.CallToolResult handleCheckApproval(CallerContext caller, McpSchema.CallToolRequest request) {
        UUID approvalId = parseApprovalId(request.arguments());
        if (approvalId == null) {
            return errorResult("Onay bulunamadı");
        }
        Approval approval = approvals.findOptional(approvalId).orElse(null);
        // Başkasının onayının varlığı sızdırılmaz.
        if (approval == null || !caller.agentId().equals(approval.agentId())) {
            return errorResult("Onay bulunamadı");
        }

        return switch (approval.status()) {
            case APPROVED -> approvals.executeOnce(approval, caller);
            case REJECTED -> rejectedResult(approval);
            case EXPIRED -> expiredResult(approval);
            case PENDING -> !approval.expiresAt().isAfter(approvals.now())
                    ? expiredResult(approval)
                    : pendingStatusResult(approval);
        };
    }

    private static UUID parseApprovalId(Map<String, Object> arguments) {
        if (arguments == null || !(arguments.get("approval_id") instanceof String raw) || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    private McpSchema.CallToolResult pendingErrorResult(Approval approval) {
        String approvalUrl = approvalProperties.approvalUrl(approval.id());
        String message = "Bu çağrı insan onayı gerektiriyor (status: PENDING, approval_id: " + approval.id()
                + "). Onay linki: " + approvalUrl
                + ". Durumu `gateway.check_approval` aracıyla sorgulayın.";
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(pendingStructuredContent(approval.id(), approvalUrl))
                .isError(true)
                .build();
    }

    private McpSchema.CallToolResult pendingStatusResult(Approval approval) {
        String approvalUrl = approvalProperties.approvalUrl(approval.id());
        String message = "Onay bekleniyor (approval_id: " + approval.id() + "). Onay linki: " + approvalUrl;
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(pendingStructuredContent(approval.id(), approvalUrl))
                .isError(false)
                .build();
    }

    private static Map<String, Object> pendingStructuredContent(UUID approvalId, String approvalUrl) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("approval_id", approvalId.toString());
        content.put("status", ApprovalStatus.PENDING.name());
        content.put("approval_url", approvalUrl);
        return content;
    }

    private static McpSchema.CallToolResult rejectedResult(Approval approval) {
        String reason = approval.decisionReason() == null ? "" : approval.decisionReason();
        String message = "Onaycı reddetti (approval_id: " + approval.id() + "). Gerekçe: " + reason;
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approval_id", approval.id().toString());
        structured.put("status", ApprovalStatus.REJECTED.name());
        structured.put("reason", reason);
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(structured)
                .isError(true)
                .build();
    }

    private static McpSchema.CallToolResult expiredResult(Approval approval) {
        String message = "Onay süresi doldu (approval_id: " + approval.id() + ")";
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("approval_id", approval.id().toString());
        structured.put("status", ApprovalStatus.EXPIRED.name());
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .structuredContent(structured)
                .isError(true)
                .build();
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .isError(true)
                .build();
    }
}
