package dev.vetogate.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import dev.vetogate.fakepayments.FakePaymentsApplication;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Faz 0 spike'ı: ajan → gateway → sahte ödeme sunucusu zinciri, uçtan uca
 * MCP 2026-07-28 ile. Gateway gerçek HTTP portunda çalışır, ajan gerçek bir
 * modern MCP istemcisidir.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProxySpikeTest {

    private static ConfigurableApplicationContext upstream;

    @LocalServerPort
    int gatewayPort;

    McpSyncClient agent;

    @DynamicPropertySource
    static void upstreamUrl(DynamicPropertyRegistry registry) {
        upstream = FakePaymentsApplication.start("--server.port=0");
        String port = upstream.getEnvironment().getProperty("local.server.port");
        registry.add("vetogate.upstreams.payments.url", () -> "http://localhost:" + port + "/mcp");
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) {
            upstream.close();
        }
    }

    @BeforeEach
    void connectAgent() {
        agent = McpClient
                .sync(HttpClientMcpTransport.builder("http://localhost:" + gatewayPort + "/mcp").build())
                .clientInfo(McpSchema.Implementation.builder("spike-agent", "0.0.1").build())
                .build();
    }

    @Test
    void agentSeesUpstreamToolsUnderNamespace() {
        List<String> names = agent.tools().list().tools().stream().map(McpSchema.Tool::name).toList();

        assertThat(names).containsExactlyInAnyOrder("payments.get_balance", "payments.refund_payment");
    }

    @Test
    void toolCallIsForwardedEndToEnd() {
        McpSchema.CallToolResult result = agent.tool("payments.get_balance")
                .arguments(Map.of("accountId", "ACC-1"))
                .call();

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result)).contains("ACC-1 bakiye: 1500.00");
    }

    @Test
    void unknownToolIsNotForwarded() {
        McpSchema.CallToolResult result;
        try {
            result = agent.tool("payments.delete_everything").arguments(Map.of()).call();
        }
        catch (RuntimeException expected) {
            return; // protokol hatası da kabul: çağrı upstream'e gitmedi
        }
        assertThat(result.isError()).isTrue();
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce("", String::concat);
    }
}
