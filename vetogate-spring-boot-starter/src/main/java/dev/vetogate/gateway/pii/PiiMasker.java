package dev.vetogate.gateway.pii;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import dev.vetogate.gateway.policy.Glob;
import io.modelcontextprotocol.modern.McpSchema;

import org.springframework.stereotype.Component;

/**
 * Masks personally identifiable information (PII) in plain text, JSON-like structures, and MCP
 * {@link McpSchema.CallToolResult} payloads.
 * <p>
 * Detectors run in a fixed order (IBAN and card before email, phone, Turkish national ID, and custom
 * patterns) over the original string so later detectors never match inside an already-masked span.
 * Neither raw nor masked values are ever logged.
 */
@Component
public class PiiMasker {

    private final PiiProperties properties;

    private final List<PiiDetector> detectors;

    private final List<Glob> toolGlobs;

    public PiiMasker(PiiProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");

        List<PiiDetector> active = new ArrayList<>();
        for (BuiltInPiiDetector builtIn : BuiltInPiiDetector.values()) {
            if (properties.detectors().contains(builtIn.type())) {
                active.add(builtIn);
            }
        }
        properties.custom().forEach((name, regex) ->
                active.add(new CustomPiiDetector(name, Pattern.compile(regex))));
        this.detectors = List.copyOf(active);

        this.toolGlobs = properties.tools().stream()
                .map(Glob::compile)
                .toList();
    }

    /** Returns a no-op masker with PII masking disabled. */
    public static PiiMasker disabled() {
        return new PiiMasker(PiiProperties.disabled());
    }

    /** Returns {@code true} if PII masking is enabled in configuration. */
    public boolean isEnabled() {
        return properties.enabled();
    }

    /** Returns {@code true} if PII masking is enabled and {@code toolName} matches {@code vetogate.pii.tools}. */
    public boolean appliesTo(String toolName) {
        if (!properties.enabled() || toolName == null) {
            return false;
        }
        for (Glob glob : toolGlobs) {
            if (glob.matches(toolName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Masks all detected PII spans in {@code text}.
     * Returns the original string instance and an empty count map when disabled or nothing matched.
     */
    public MaskedText mask(String text) {
        if (text == null || text.isEmpty() || !properties.enabled() || detectors.isEmpty()) {
            return new MaskedText(text, Map.of());
        }

        List<Span> accepted = new ArrayList<>();
        for (PiiDetector detector : detectors) {
            for (PiiDetector.Match match : detector.findMatches(text)) {
                if (!overlapsAny(accepted, match.start(), match.end())) {
                    String replacement = detector.mask(match.matched(), properties.mode());
                    accepted.add(new Span(match.start(), match.end(), detector.type(), replacement));
                }
            }
        }

        if (accepted.isEmpty()) {
            return new MaskedText(text, Map.of());
        }

        accepted.sort(Comparator.comparingInt(Span::start));

        StringBuilder out = new StringBuilder(text.length());
        Map<String, Integer> counts = new LinkedHashMap<>();
        int cursor = 0;
        for (Span span : accepted) {
            out.append(text, cursor, span.start());
            out.append(span.replacement());
            cursor = span.end();
            counts.merge(span.detectorName(), 1, Integer::sum);
        }
        out.append(text, cursor, text.length());
        return new MaskedText(out.toString(), counts);
    }

    /**
     * Recursively masks every {@code String} inside {@code Map} and {@code List} containers,
     * returning a deep copy with map keys and non-string scalars left untouched.
     */
    public MaskedJson maskJson(Object value) {
        if (value == null || !properties.enabled() || detectors.isEmpty()) {
            return new MaskedJson(value, Map.of());
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        Object masked = maskJsonValue(value, counts);
        return new MaskedJson(masked, counts);
    }

    /** Convenience helper for masking a tool's {@code Map<String, Object>} arguments. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> maskArguments(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty() || !properties.enabled() || detectors.isEmpty()) {
            return arguments;
        }
        return (Map<String, Object>) maskJson(arguments).value();
    }

    /**
     * Masks {@code TextContent.text} and {@code structuredContent} of an MCP tool result.
     * Non-text content blocks remain unchanged, and the exact same {@code result} instance is
     * returned when nothing matched.
     */
    public McpSchema.CallToolResult mask(McpSchema.CallToolResult result) {
        return maskResult(result).result();
    }

    /**
     * Masks {@code TextContent.text} and {@code structuredContent} of an MCP tool result,
     * returning both the masked result (same instance if unchanged) and per-type match counts.
     */
    public MaskedToolResult maskResult(McpSchema.CallToolResult result) {
        if (result == null || !properties.enabled() || detectors.isEmpty()) {
            return new MaskedToolResult(result, Map.of());
        }

        Map<String, Integer> counts = new LinkedHashMap<>();
        boolean changed = false;

        var content = result.content();
        String[] maskedTexts = null;
        if (content != null && !content.isEmpty()) {
            maskedTexts = new String[content.size()];
            for (int i = 0; i < content.size(); i++) {
                var item = content.get(i);
                if (item instanceof McpSchema.TextContent textContent) {
                    MaskedText masked = mask(textContent.text());
                    if (masked.masked()) {
                        changed = true;
                        maskedTexts[i] = masked.text();
                        mergeCounts(counts, masked.counts());
                    }
                }
            }
        }

        Object structured = result.structuredContent();
        Object maskedStructured = structured;
        if (structured != null) {
            MaskedJson maskedJson = maskJson(structured);
            if (maskedJson.masked()) {
                changed = true;
                maskedStructured = maskedJson.value();
                mergeCounts(counts, maskedJson.counts());
            }
        }

        if (!changed) {
            return new MaskedToolResult(result, Map.of());
        }

        McpSchema.CallToolResult.Builder builder = McpSchema.CallToolResult.builder();
        if (content != null) {
            for (int i = 0; i < content.size(); i++) {
                if (maskedTexts != null && maskedTexts[i] != null) {
                    builder.addContent(McpSchema.TextContent.builder(maskedTexts[i]).build());
                }
                else {
                    builder.addContent(content.get(i));
                }
            }
        }
        if (maskedStructured != null) {
            builder.structuredContent(maskedStructured);
        }
        if (result.isError() != null) {
            builder.isError(result.isError());
        }
        return new MaskedToolResult(builder.build(), counts);
    }

    private Object maskJsonValue(Object value, Map<String, Integer> counts) {
        if (value == null) {
            return null;
        }
        if (value instanceof String str) {
            MaskedText masked = mask(str);
            mergeCounts(counts, masked.counts());
            return masked.text();
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(entry.getKey(), maskJsonValue(entry.getValue(), counts));
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object element : list) {
                copy.add(maskJsonValue(element, counts));
            }
            return Collections.unmodifiableList(copy);
        }
        return value;
    }

    private static boolean overlapsAny(List<Span> accepted, int start, int end) {
        for (Span span : accepted) {
            if (start < span.end() && end > span.start()) {
                return true;
            }
        }
        return false;
    }

    private static void mergeCounts(Map<String, Integer> target, Map<String, Integer> addition) {
        addition.forEach((type, count) -> target.merge(type, count, Integer::sum));
    }

    private record Span(int start, int end, String detectorName, String replacement) {
    }
}
