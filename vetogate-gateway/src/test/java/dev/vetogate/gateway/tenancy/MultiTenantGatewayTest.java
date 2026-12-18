package dev.vetogate.gateway.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import dev.vetogate.gateway.autoconfigure.VetogateSchemaMigrator;
import dev.vetogate.gateway.catalog.GatewayToolRepository;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.modern.server.feature.McpSyncToolRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * End-to-end multi-tenant isolation tests covering identity, catalog visibility, cross-tenant call
 * rejection, per-tenant policies, budget and loop breaker isolation, approval isolation, audit
 * scoping, admin-gated chain verification, and V1/V2-to-V3 Flyway migration compatibility.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.approval.sync-wait=150ms",
        "vetogate.budget.limits.session.calls=3",
        "vetogate.budget.limits.agent.calls=3",
        "vetogate.budget.limits.user.calls=100",
        "vetogate.budget.loop.threshold=3",
        "vetogate.budget.loop.window=60s",
        "vetogate.budget.loop.cooldown=5m",
        "vetogate.tenancy.enabled=true",
        "vetogate.tenancy.tenants.acme.policy-location=classpath:policy-tenant-acme.yml",
        "vetogate.tenancy.tenants.acme.upstreams[0]=payments",
        "vetogate.tenancy.tenants.acme.budget.session.calls=2",
        "vetogate.tenancy.tenants.acme.budget.agent.calls=2",
        "vetogate.tenancy.tenants.globex.upstreams[0]=db"
})
class MultiTenantGatewayTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static ConfigurableApplicationContext payments;

    private static ConfigurableApplicationContext db;

    @LocalServerPort
    int gatewayPort;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    McpSyncToolRepository toolRepository;

    @DynamicPropertySource
    static void registerUpstreams(DynamicPropertyRegistry registry) {
        if (payments == null) {
            payments = TestUpstreams.startPayments();
        }
        if (db == null) {
            db = TestUpstreams.startDb();
        }
        registry.add("vetogate.upstreams.payments.url", () -> TestUpstreams.url(payments));
        registry.add("vetogate.upstreams.db.url", () -> TestUpstreams.url(db));
    }

    @AfterAll
    static void stopUpstreams() {
        if (payments != null) {
            payments.close();
            payments = null;
        }
        if (db != null) {
            db.close();
            db = null;
        }
    }

    @BeforeEach
    void resetAuditEvents() {
        jdbc.sql("truncate table audit_events").update();
    }

    @Test
    void rejectsMissingAndUnknownTenantOnMcpAndApiEndpoints() throws Exception {
        String missingTenantAgent = TestTokens.agent("no-tenant-agent");
        String unknownTenantAgent = TestTokens.agentForTenant("bad-tenant-agent", "ayse", "unknown-tenant");

        HttpResponse<String> mcpMissing = post("/mcp", missingTenantAgent, "{}");
        assertTenantForbidden(mcpMissing);

        HttpResponse<String> mcpUnknown = post("/mcp", unknownTenantAgent, "{}");
        assertTenantForbidden(mcpUnknown);

        assertTenantForbidden(get("/api/approvals", TestTokens.approver("mehmet")));
        assertTenantForbidden(get("/api/approvals", TestTokens.approverForTenant("mehmet", "unknown-tenant")));

        assertTenantForbidden(get("/api/audit/events", TestTokens.auditor("auditor-1")));
        assertTenantForbidden(get("/api/audit/events", TestTokens.auditorForTenant("auditor-1", "unknown-tenant")));

        assertTenantForbidden(get("/api/circuits", TestTokens.admin("ops-admin")));
        assertTenantForbidden(get("/api/circuits", TestTokens.adminForTenant("ops-admin", "unknown-tenant")));
    }

    @Test
    void catalogVisibilityIsRestrictedToEachTenantsUpstreamsAndPolicy() {
        McpSyncClient acmeClient = agent("acme-cat-" + UUID.randomUUID(), "ayse", "acme");
        McpSyncClient globexClient = agent("globex-cat-" + UUID.randomUUID(), "ayse", "globex");

        List<String> acmeTools = acmeClient.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(acmeTools).containsExactlyInAnyOrder(
                "payments.get_balance",
                "payments.refund_payment",
                "gateway.check_approval");
        assertThat(acmeTools).noneMatch(name -> name.startsWith("db."));

        List<String> globexTools = globexClient.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(globexTools).containsExactlyInAnyOrder(
                "db.read_customer",
                "db.read_ticket",
                "gateway.check_approval");
        assertThat(globexTools).noneMatch(name -> name.startsWith("payments."));
    }

    @Test
    void crossTenantToolCallIsDeniedLikeUnknownToolWithoutCallingUpstream() {
        assertThat(toolRepository).isInstanceOf(GatewayToolRepository.class);

        String agentId = "globex-deny-" + UUID.randomUUID();
        McpRequestContext acmeContext = requestContext(new CallerContext(
                "acme-verify-" + UUID.randomUUID(), "ayse", "sess-" + UUID.randomUUID(),
                UUID.randomUUID().toString(), "acme"));
        McpRequestContext globexContext = requestContext(new CallerContext(
                agentId, "ayse", "sess-" + UUID.randomUUID(),
                UUID.randomUUID().toString(), "globex"));

        // Sanity checks: payments.get_balance exists for acme, and globex's context resolves its own tool.
        assertThat(toolRepository.find(acmeContext, "payments.get_balance")).isNotNull();
        assertThat(toolRepository.find(globexContext, "db.read_customer")).isNotNull();

        TestUpstreams.SeenCorrelationIds paymentsSeen = payments.getBean(TestUpstreams.SeenCorrelationIds.class);
        int seenBefore = paymentsSeen.values().size();

        // Exercise the server-side tool lookup/invocation entry point directly:
        // cross-tenant lookup returns the exact same null (unknown tool) outcome as a nonexistent tool.
        McpSyncTool crossTenantTool = toolRepository.find(globexContext, "payments.get_balance");
        McpSyncTool unknownTool = toolRepository.find(globexContext, "nonexistent.tool");

        assertThat(crossTenantTool).isNull();
        assertThat(unknownTool).isNull();
        assertThat(crossTenantTool).isEqualTo(unknownTool);
        assertThat(paymentsSeen.values()).hasSize(seenBefore);

        // Client-side check: the cross-tenant tool is absent from globex's tools/list.
        McpSyncClient globexClient = agent(agentId, "ayse", "globex");
        List<String> globexTools = globexClient.tools().list().tools().stream()
                .map(McpSchema.Tool::name)
                .toList();
        assertThat(globexTools).doesNotContain("payments.get_balance");
        assertThat(paymentsSeen.values()).hasSize(seenBefore);
    }

    @Test
    void tenantPolicyVersionInAuditStartsWithTenantPrefix() throws Exception {
        String agentId = "acme-ver-" + UUID.randomUUID();
        McpSchema.CallToolResult result = agent(agentId, "ayse", "acme")
                .tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);

        HttpResponse<String> response = get(
                "/api/audit/events?type=tool_call.forwarded&agent=" + agentId,
                TestTokens.auditorForTenant("acme-auditor", "acme"));
        assertThat(response.statusCode()).isEqualTo(200);

        JsonNode events = JSON.readTree(response.body()).get("events");
        assertThat(events).hasSize(1);
        JsonNode event = events.get(0);
        assertThat(event.get("policyVersion").asString()).startsWith("tenant:acme/2026-12-18.acme@");
        assertThat(event.get("details").get("tenant").asString()).isEqualTo("acme");
    }

    @Test
    void budgetCountersAndOverridesAreIsolatedAcrossTenantsWithSameAgentAndSession() {
        String sharedAgent = "shared-agent-" + UUID.randomUUID();
        String sharedSession = "sess-" + UUID.randomUUID();

        McpSyncClient acmeClient = agent(sharedAgent, "ayse", "acme", sharedSession);
        McpSyncClient globexClient = agent(sharedAgent, "ayse", "globex", sharedSession);

        // Acme has a tenant override of 2 calls per session/agent.
        assertThat(acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1")).call().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-2")).call().isError()).isNotEqualTo(Boolean.TRUE);

        McpSchema.CallToolResult acmeThird = acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-3")).call();
        assertThat(acmeThird.isError()).isTrue();
        assertThat(structured(acmeThird).get("vetogate_error")).isEqualTo("budget_exceeded");
        assertThat(((Number) structured(acmeThird).get("limit")).longValue()).isEqualTo(2L);

        // Globex uses the exact same agentId and sessionId and must not be affected by acme's counters;
        // globex inherits the global limit of 3 calls.
        assertThat(globexClient.tool("db.read_customer")
                .arguments(Map.of("customerId", "C-1")).call().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(globexClient.tool("db.read_customer")
                .arguments(Map.of("customerId", "C-2")).call().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(globexClient.tool("db.read_customer")
                .arguments(Map.of("customerId", "C-3")).call().isError()).isNotEqualTo(Boolean.TRUE);

        McpSchema.CallToolResult globexFourth = globexClient.tool("db.read_customer")
                .arguments(Map.of("customerId", "C-4")).call();
        assertThat(globexFourth.isError()).isTrue();
        assertThat(structured(globexFourth).get("vetogate_error")).isEqualTo("budget_exceeded");
        assertThat(((Number) structured(globexFourth).get("limit")).longValue()).isEqualTo(3L);
    }

    @Test
    void circuitsAreScopedToCallersTenant() throws Exception {
        String agentId = "loop-agent-" + UUID.randomUUID();
        McpSyncClient acmeClient = agent(agentId, "ayse", "acme");

        // Loop threshold is 3 (checked before budget); 3rd identical call opens acme's circuit.
        assertThat(acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-LOOP")).call().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-LOOP")).call().isError()).isNotEqualTo(Boolean.TRUE);
        McpSchema.CallToolResult tripped = acmeClient.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-LOOP")).call();
        assertThat(tripped.isError()).isTrue();
        assertThat(structured(tripped).get("vetogate_error")).isEqualTo("loop_detected");

        String acmeAdmin = TestTokens.adminForTenant("acme-admin", "acme");
        String globexAdmin = TestTokens.adminForTenant("globex-admin", "globex");

        HttpResponse<String> acmeCircuits = get("/api/circuits", acmeAdmin);
        assertThat(acmeCircuits.statusCode()).isEqualTo(200);
        String circuitId = null;
        for (JsonNode item : JSON.readTree(acmeCircuits.body())) {
            if (agentId.equals(item.path("agentId").asString(""))) {
                circuitId = item.get("id").asString();
                break;
            }
        }
        assertThat(circuitId).isNotBlank();

        // Globex admin cannot see or reset acme's circuit.
        HttpResponse<String> globexCircuits = get("/api/circuits", globexAdmin);
        assertThat(globexCircuits.statusCode()).isEqualTo(200);
        assertThat(globexCircuits.body()).doesNotContain(circuitId);
        assertThat(delete("/api/circuits/" + circuitId, globexAdmin).statusCode()).isEqualTo(404);

        // Acme admin can reset its own circuit.
        assertThat(delete("/api/circuits/" + circuitId, acmeAdmin).statusCode()).isEqualTo(204);
    }

    @Test
    void approvalsAreIsolatedByTenantAndCrossTenantBehavesAs404() throws Exception {
        String sharedAgentId = "approval-agent-" + UUID.randomUUID();
        McpSyncClient acmeClient = agent(sharedAgentId, "ayse", "acme");

        McpSchema.CallToolResult pending = acmeClient.tool("payments.refund_payment")
                .arguments(Map.of("accountId", "ACC-MT-HIGH", "amount", 5000))
                .call();
        assertThat(pending.isError()).isTrue();
        String approvalId = structured(pending).get("approval_id").toString();

        String globexApprover = TestTokens.approverForTenant("mehmet", "globex");
        String acmeApprover = TestTokens.approverForTenant("mehmet", "acme");

        // Globex approver cannot see, approve, or reject acme's approval (404).
        assertThat(get("/api/approvals/" + approvalId, globexApprover).statusCode()).isEqualTo(404);
        assertThat(post("/api/approvals/" + approvalId + "/approve", globexApprover, "{}").statusCode()).isEqualTo(404);
        assertThat(post("/api/approvals/" + approvalId + "/reject", globexApprover, "{\"reason\":\"no\"}")
                .statusCode()).isEqualTo(404);
        HttpResponse<String> globexList = get("/api/approvals", globexApprover);
        assertThat(globexList.statusCode()).isEqualTo(200);
        assertThat(globexList.body()).doesNotContain(approvalId);

        // Globex agent with the exact same agentId cannot poll acme's approval via gateway.check_approval.
        McpSchema.CallToolResult globexPoll = agent(sharedAgentId, "ayse", "globex")
                .tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(globexPoll.isError()).isTrue();
        assertThat(text(globexPoll)).contains("Approval not found");

        // Acme approver sees the approval with tenantId=acme and can approve it.
        HttpResponse<String> acmeGet = get("/api/approvals/" + approvalId, acmeApprover);
        assertThat(acmeGet.statusCode()).isEqualTo(200);
        JsonNode approvalJson = JSON.readTree(acmeGet.body());
        assertThat(approvalJson.get("tenantId").asString()).isEqualTo("acme");
        assertThat(approvalJson.get("status").asString()).isEqualTo("PENDING");

        HttpResponse<String> acmeApprove = post("/api/approvals/" + approvalId + "/approve", acmeApprover,
                "{\"reason\":\"Approved for acme\"}");
        assertThat(acmeApprove.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(acmeApprove.body()).get("status").asString()).isEqualTo("APPROVED");

        // Acme agent executes the approved call once.
        McpSchema.CallToolResult executed = acmeClient.tool("gateway.check_approval")
                .arguments(Map.of("approval_id", approvalId))
                .call();
        assertThat(executed.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(executed)).contains("Refund processed: ACC-MT-HIGH 5000.0");
    }

    @Test
    void auditEventsAreScopedPerTenantAndVerifyRequiresAdminScope() throws Exception {
        String acmeAgent = "audit-acme-" + UUID.randomUUID();
        String globexAgent = "audit-globex-" + UUID.randomUUID();

        assertThat(agent(acmeAgent, "ayse", "acme").tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1")).call().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(agent(globexAgent, "ali", "globex").tool("db.read_customer")
                .arguments(Map.of("customerId", "C-1")).call().isError()).isNotEqualTo(Boolean.TRUE);

        HttpResponse<String> globexAudit = get("/api/audit/events", TestTokens.auditorForTenant("globex-aud", "globex"));
        assertThat(globexAudit.statusCode()).isEqualTo(200);
        JsonNode globexEvents = JSON.readTree(globexAudit.body()).get("events");
        assertThat(globexEvents.size()).isGreaterThanOrEqualTo(2);
        for (JsonNode event : globexEvents) {
            assertThat(event.get("details").get("tenant").asString()).isEqualTo("globex");
            assertThat(event.path("agentId").asString("")).isNotEqualTo(acmeAgent);
            assertThat(event.path("tool").asString("")).doesNotStartWith("payments.");
        }

        HttpResponse<String> acmeAudit = get("/api/audit/events", TestTokens.auditorForTenant("acme-aud", "acme"));
        assertThat(acmeAudit.statusCode()).isEqualTo(200);
        JsonNode acmeEvents = JSON.readTree(acmeAudit.body()).get("events");
        assertThat(acmeEvents.size()).isGreaterThanOrEqualTo(2);
        for (JsonNode event : acmeEvents) {
            assertThat(event.get("details").get("tenant").asString()).isEqualTo("acme");
            assertThat(event.path("agentId").asString("")).isNotEqualTo(globexAgent);
            assertThat(event.path("tool").asString("")).doesNotStartWith("db.");
        }

        // Verify requires vetogate:admin in addition to vetogate:audit when tenancy is enabled.
        HttpResponse<String> verifyWithoutAdmin = get("/api/audit/verify",
                TestTokens.auditorForTenant("acme-aud", "acme"));
        assertThat(verifyWithoutAdmin.statusCode()).isEqualTo(403);
        assertThat(verifyWithoutAdmin.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));

        HttpResponse<String> verifyWithAdmin = get("/api/audit/verify",
                TestTokens.auditorAdminForTenant("platform-admin", "acme"));
        assertThat(verifyWithAdmin.statusCode()).isEqualTo(200);
        JsonNode verifyJson = JSON.readTree(verifyWithAdmin.body());
        assertThat(verifyJson.get("valid").booleanValue()).isTrue();
        assertThat(verifyJson.get("checked").asLong())
                .isGreaterThanOrEqualTo(acmeEvents.size() + globexEvents.size());
    }

    @Test
    void v3MigrationUpgradesExistingV1V2DatabaseWithExistingRows() throws Exception {
        String schema = "vetogate_v3_upgrade_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("create schema " + schema);
        }
        try {
            // Migrate only to V2 (existing single-tenant installation).
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .locations(VetogateSchemaMigrator.MIGRATIONS_LOCATION)
                    .table(VetogateSchemaMigrator.HISTORY_TABLE)
                    .target("2")
                    .load()
                    .migrate();

            UUID legacyApprovalId = UUID.randomUUID();
            try (Connection conn = dataSource.getConnection()) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        insert into %s.approvals (
                            id, tool, upstream, upstream_tool, arguments,
                            agent_id, on_behalf_of, session_id, correlation_id,
                            policy_version, rule_id, status, created_at, expires_at
                        ) values (
                            ?, 'payments.refund_payment', 'payments', 'refund_payment', '{}'::jsonb,
                            'legacy-agent', 'ayse', 'sess-legacy', 'corr-legacy',
                            'v1@000000000000', 'high-value-refund', 'PENDING', now(), now() + interval '15 minutes'
                        )
                        """.formatted(schema))) {
                    ps.setObject(1, legacyApprovalId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        insert into %s.audit_events (
                            seq, id, occurred_at, event_type, details, prev_hash, hash
                        ) values (
                            1, ?, now(), 'tool_call.forwarded', '{"note":"legacy"}',
                            '0000000000000000000000000000000000000000000000000000000000000000',
                            'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
                        )
                        """.formatted(schema))) {
                    ps.setObject(1, UUID.randomUUID());
                    ps.executeUpdate();
                }
            }

            // Apply V3 migration on top of the populated V1/V2 schema.
            Flyway.configure()
                    .dataSource(dataSource)
                    .schemas(schema)
                    .locations(VetogateSchemaMigrator.MIGRATIONS_LOCATION)
                    .table(VetogateSchemaMigrator.HISTORY_TABLE)
                    .load()
                    .migrate();

            try (Connection conn = dataSource.getConnection();
                    PreparedStatement ps = conn.prepareStatement(
                            "select tenant_id from %s.approvals where id = ?".formatted(schema))) {
                ps.setObject(1, legacyApprovalId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString("tenant_id")).isNull();
                }
            }
            try (Connection conn = dataSource.getConnection();
                    Statement stmt = conn.createStatement();
                    ResultSet rs = stmt.executeQuery(
                            "select count(*) from %s.audit_events where (cast(details as jsonb) ->> 'tenant') = 'acme'"
                                    .formatted(schema))) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isZero();
            }
        }
        finally {
            try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("drop schema if exists " + schema + " cascade");
            }
        }
    }

    private void assertTenantForbidden(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(ct -> assertThat(ct).contains("application/problem+json"));
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("detail").asString()).isEqualTo("Tenant is missing or unknown");
    }

    private static McpRequestContext requestContext(CallerContext caller) {
        McpTransportContext transportContext = McpTransportContext.create(Map.of(CallerContext.KEY, caller));
        McpRequestContext context = mock(McpRequestContext.class);
        when(context.transportContext()).thenReturn(transportContext);
        return context;
    }

    private McpSyncClient agent(String agentId, String onBehalfOf, String tenant) {
        return agent(agentId, onBehalfOf, tenant, null);
    }

    private McpSyncClient agent(String agentId, String onBehalfOf, String tenant, String sessionId) {
        String token = TestTokens.agentForTenant(agentId, onBehalfOf, tenant, sessionId);
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder(agentId, "0.0.1").build())
                .build();
    }

    private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "*/*")
                .GET()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private HttpResponse<String> post(String path, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    private HttpResponse<String> delete(String path, String token) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + gatewayPort + path))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .DELETE()
                .build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(McpSchema.CallToolResult result) {
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        return (Map<String, Object>) result.structuredContent();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
