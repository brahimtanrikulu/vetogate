package dev.vetogate.gateway.autoconfigure;

import dev.vetogate.gateway.approval.ApprovalContextController;
import dev.vetogate.gateway.approval.ApprovalController;
import dev.vetogate.gateway.approval.ApprovalDisplayProperties;
import dev.vetogate.gateway.approval.ApprovalExceptionHandler;
import dev.vetogate.gateway.approval.ApprovalProperties;
import dev.vetogate.gateway.approval.ApprovalRepository;
import dev.vetogate.gateway.approval.ApprovalService;
import dev.vetogate.gateway.approval.ApprovalWebhookClient;
import dev.vetogate.gateway.audit.AuditCheckpointService;
import dev.vetogate.gateway.audit.AuditController;
import dev.vetogate.gateway.audit.AuditExceptionHandler;
import dev.vetogate.gateway.audit.AuditLog;
import dev.vetogate.gateway.audit.AuditProperties;
import dev.vetogate.gateway.audit.AuditRepository;
import dev.vetogate.gateway.audit.AuditVerifier;
import dev.vetogate.gateway.budget.BudgetProperties;
import dev.vetogate.gateway.budget.BudgetService;
import dev.vetogate.gateway.budget.CircuitController;
import dev.vetogate.gateway.budget.CircuitExceptionHandler;
import dev.vetogate.gateway.catalog.GatewayToolRepository;
import dev.vetogate.gateway.catalog.ToolPinRegistry;
import dev.vetogate.gateway.catalog.UpstreamToolCatalog;
import dev.vetogate.gateway.config.RequiredSettings;
import dev.vetogate.gateway.observability.VetogateObservations;
import dev.vetogate.gateway.pii.PiiMasker;
import dev.vetogate.gateway.pii.PiiProperties;
import dev.vetogate.gateway.policy.PolicyConfig;
import dev.vetogate.gateway.policy.PolicyProperties;
import dev.vetogate.gateway.security.AgentIdentityProperties;
import dev.vetogate.gateway.security.SecurityConfig;
import dev.vetogate.gateway.slack.SlackApprovalNotifier;
import dev.vetogate.gateway.slack.SlackClient;
import dev.vetogate.gateway.slack.SlackInteractionController;
import dev.vetogate.gateway.slack.SlackProperties;
import dev.vetogate.gateway.slack.SlackSignatureVerifier;
import dev.vetogate.gateway.tenancy.TenancyProperties;
import dev.vetogate.gateway.tenancy.TenancyValidator;
import dev.vetogate.gateway.ui.DevTokenController;
import dev.vetogate.gateway.ui.UiConfigController;
import dev.vetogate.gateway.ui.UiController;
import dev.vetogate.gateway.ui.UiProperties;
import dev.vetogate.gateway.upstream.UpstreamClients;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import dev.vetogate.gateway.upstream.UpstreamProperties;
import dev.vetogate.gateway.web.CorrelationIdFilter;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot auto-configuration that wires the complete Vetogate gateway without component scanning.
 * <p>
 * Runs before Spring AI's modern MCP server auto-configurations and Spring Boot's security / OAuth2
 * resource server auto-configurations so Vetogate's tool repository, transport context extractor,
 * security filter chains, and token validator/decoder take precedence over default beans.
 * Set {@code vetogate.enabled=false} to disable the gateway completely.
 */
@AutoConfiguration(beforeName = {
        "org.springframework.ai.mcp.server.common.autoconfigure.McpServerModernAutoConfiguration",
        "org.springframework.ai.mcp.server.common.autoconfigure.ModernToolCallbackConverterAutoConfiguration",
        "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration"
})
@ConditionalOnProperty(prefix = "vetogate", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
@EnableConfigurationProperties({
        AgentIdentityProperties.class,
        ApprovalDisplayProperties.class,
        ApprovalProperties.class,
        AuditProperties.class,
        BudgetProperties.class,
        PiiProperties.class,
        PolicyProperties.class,
        SlackProperties.class,
        TenancyProperties.class,
        UiProperties.class,
        UpstreamProperties.class,
        UpstreamToolCatalog.CatalogProperties.class
})
@Import({
        VetogateSchemaMigrator.class,
        ApprovalContextController.class,
        ApprovalController.class,
        ApprovalExceptionHandler.class,
        ApprovalRepository.class,
        ApprovalService.class,
        ApprovalWebhookClient.class,
        AuditCheckpointService.class,
        AuditController.class,
        AuditExceptionHandler.class,
        AuditLog.class,
        AuditRepository.class,
        AuditVerifier.class,
        BudgetService.class,
        CircuitController.class,
        CircuitExceptionHandler.class,
        GatewayToolRepository.class,
        ToolPinRegistry.class,
        UpstreamToolCatalog.class,
        RequiredSettings.class,
        VetogateObservations.class,
        PiiMasker.class,
        PolicyConfig.class,
        SecurityConfig.class,
        SlackApprovalNotifier.class,
        SlackClient.class,
        SlackInteractionController.class,
        SlackSignatureVerifier.class,
        TenancyValidator.class,
        DevTokenController.class,
        UiConfigController.class,
        UiController.class,
        UpstreamClients.class,
        UpstreamInvoker.class,
        CorrelationIdFilter.class,
        VetogateTracingConfiguration.class
})
public class VetogateAutoConfiguration {
}
