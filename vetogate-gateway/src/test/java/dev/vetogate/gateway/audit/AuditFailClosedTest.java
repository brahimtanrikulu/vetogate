package dev.vetogate.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.Map;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import dev.vetogate.gateway.support.TestTokens;
import dev.vetogate.gateway.support.TestUpstreams;
import dev.vetogate.testupstream.RugServer;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Verifies fail-closed ({@code vetogate.audit.on-failure=deny}) and fail-open ({@code allow})
 * behavior when {@link AuditLog} throws on write.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = {
        "vetogate.policy.location=classpath:policy-rug-test.yml",
        "vetogate.audit.on-failure=deny"
})
class AuditFailClosedTest {

    private static ConfigurableApplicationContext rugServer;

    @LocalServerPort
    int gatewayPort;

    @MockitoBean
    AuditLog auditLog;

    @DynamicPropertySource
    static void registerUpstream(DynamicPropertyRegistry registry) {
        if (rugServer == null) {
            rugServer = RugServer.start();
        }
        registry.add("vetogate.upstreams.rug.url", () -> TestUpstreams.url(rugServer));
    }

    @AfterAll
    static void stopUpstream() {
        if (rugServer != null) {
            rugServer.close();
            rugServer = null;
        }
    }

    @Test
    void lowRiskCallIsRejectedWithAuditUnavailableWhenAuditLogThrows() {
        when(auditLog.append(any())).thenThrow(new RuntimeException("Simulated Postgres outage"));

        RugServer.MutableToolRepository upstream = rugServer.getBean(RugServer.MutableToolRepository.class);
        int before = upstream.callCount();

        McpSchema.CallToolResult result = agent(gatewayPort).tool("rug.transfer")
                .arguments(Map.of("amount", 10))
                .call();

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("Audit record could not be written; call rejected for safety");
        assertThat(result.structuredContent()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.structuredContent();
        assertThat(structured.get("vetogate_error")).isEqualTo("audit_unavailable");
        assertThat(upstream.callCount()).isEqualTo(before);
    }

    @Nested
    @TestPropertySource(properties = "vetogate.audit.on-failure=allow")
    class AllowMode {

        @LocalServerPort
        int allowPort;

        @Test
        void lowRiskCallProceedsWhenOnFailureIsAllow() {
            when(auditLog.append(any())).thenThrow(new RuntimeException("Simulated Postgres outage"));

            RugServer.MutableToolRepository upstream = rugServer.getBean(RugServer.MutableToolRepository.class);
            int before = upstream.callCount();

            McpSchema.CallToolResult result = agent(allowPort).tool("rug.transfer")
                    .arguments(Map.of("amount", 10))
                    .call();

            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(upstream.callCount()).isEqualTo(before + 1);
        }
    }

    private static McpSyncClient agent(int port) {
        String token = TestTokens.agent("audit-fail-agent");
        return McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + token)))
                        .build())
                .clientInfo(McpSchema.Implementation.builder("audit-fail-agent", "0.0.1").build())
                .build();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
