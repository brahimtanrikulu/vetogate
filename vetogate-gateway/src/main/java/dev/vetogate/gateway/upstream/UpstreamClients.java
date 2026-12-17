package dev.vetogate.gateway.upstream;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;

import org.springframework.stereotype.Component;

/**
 * Her upstream için bir modern (2026-07-28) MCP istemcisi.
 * <p>
 * Spike: istemciler paylaşımlı ve kimliksiz. Faz 1'de çağıranın kimliği
 * (ADR-003) her isteğe {@code transportContextProvider} ile taşınacak.
 */
@Component
public class UpstreamClients {

    private final Map<String, McpSyncClient> clients = new LinkedHashMap<>();

    public UpstreamClients(UpstreamProperties properties) {
        properties.upstreams().forEach((name, upstream) -> clients.put(name, McpClient
                .sync(HttpClientMcpTransport.builder(upstream.url()).build())
                .clientInfo(McpSchema.Implementation.builder("vetogate", "0.1.0").build())
                .build()));
    }

    public Map<String, McpSyncClient> all() {
        return clients;
    }

    public Optional<McpSyncClient> get(String upstream) {
        return Optional.ofNullable(clients.get(upstream));
    }
}
