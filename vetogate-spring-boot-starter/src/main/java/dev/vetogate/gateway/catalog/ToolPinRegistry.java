package dev.vetogate.gateway.catalog;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import dev.vetogate.gateway.common.CanonicalHash;
import dev.vetogate.gateway.policy.PolicyDecider;
import io.modelcontextprotocol.modern.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tracks SHA-256 fingerprints of upstream tool definitions (schema pinning).
 * <p>
 * If an expected fingerprint is present in the policy file's {@code pins} section, it is used;
 * otherwise the first observed definition of the tool is trusted (trust on first use — stored
 * in memory and reset on process restart).
 * <p>
 * Once a tool enters {@link PinStatus#CHANGED}, it stays {@code CHANGED} for the lifetime of
 * the process even if its definition reverts (defending against silent rollback attacks).
 */
@Component
public class ToolPinRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolPinRegistry.class);

    private final Map<String, PinState> states = new ConcurrentHashMap<>();

    @Autowired
    public ToolPinRegistry(PolicyDecider policyDecider) {
        this(policyDecider.pins());
    }

    public ToolPinRegistry(Map<String, String> staticPins) {
        Objects.requireNonNull(staticPins, "staticPins");
        staticPins.forEach((catalogName, expectedHash) ->
                states.put(catalogName, new PinState(expectedHash, false)));
    }

    /**
     * Compares an original (non-namespaced) upstream tool definition against its expected
     * fingerprint.
     */
    public PinStatus check(String catalogName, McpSchema.Tool tool) {
        Objects.requireNonNull(catalogName, "catalogName");
        Objects.requireNonNull(tool, "tool");

        String actual = fingerprint(tool);
        PinStatus[] status = new PinStatus[1];
        String[] expected = new String[1];

        states.compute(catalogName, (name, current) -> {
            if (current == null) {
                status[0] = PinStatus.TRUSTED;
                return new PinState(actual, false);
            }
            expected[0] = current.expectedHash();
            if (current.changed()) {
                status[0] = PinStatus.CHANGED;
                return current;
            }
            if (current.expectedHash().equals(actual)) {
                status[0] = PinStatus.MATCH;
                return current;
            }
            status[0] = PinStatus.CHANGED;
            return new PinState(current.expectedHash(), true);
        });

        if (status[0] == PinStatus.CHANGED) {
            log.error("Tool schema changed (schema pin mismatch): upstream={} tool={} expected={} actual={}",
                    upstreamOf(catalogName), catalogName, expected[0], actual);
        }
        return status[0];
    }

    /**
     * Computes the canonical JSON SHA-256 fingerprint (lowercase hex) of the original tool definition.
     * The {@code meta} and {@code icons} fields are excluded from the fingerprint.
     */
    public static String fingerprint(McpSchema.Tool tool) {
        Objects.requireNonNull(tool, "tool");
        return CanonicalHash.sha256Json(PinnedTool.from(tool));
    }

    private static String upstreamOf(String catalogName) {
        int dot = catalogName.indexOf(UpstreamToolCatalog.SEPARATOR);
        return dot > 0 ? catalogName.substring(0, dot) : catalogName;
    }

    /** Pin verification outcome. */
    public enum PinStatus {
        /** First time observed and recorded as trusted (TOFU). */
        TRUSTED,
        /** Matched the expected fingerprint. */
        MATCH,
        /** Differed from the expected fingerprint (or previously changed). */
        CHANGED
    }

    private record PinState(String expectedHash, boolean changed) {
    }

    /** Fields included in the fingerprint (excluding {@code meta} and {@code icons}). */
    private record PinnedTool(
            String name,
            String title,
            String description,
            Object inputSchema,
            Object outputSchema,
            McpSchema.ToolAnnotations annotations) {

        static PinnedTool from(McpSchema.Tool tool) {
            return new PinnedTool(
                    tool.name(),
                    tool.title(),
                    tool.description(),
                    tool.inputSchema(),
                    tool.outputSchema(),
                    tool.annotations());
        }
    }
}
