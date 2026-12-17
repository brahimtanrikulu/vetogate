package dev.vetogate.auditcli;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Streams audit records line by line from an NDJSON file exported by {@code GET /api/audit/export}.
 * Reads {@code detailsRaw} verbatim so hashes are recomputed against the exact stored text.
 */
public final class NdjsonAuditSource implements AuditSource {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;

    public NdjsonAuditSource(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    @Override
    public void stream(Consumer<AuditRow> consumer) throws IOException {
        Objects.requireNonNull(consumer, "consumer");
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            long lineNumber = 0L;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                AuditRow row = parseLine(line, lineNumber);
                try {
                    consumer.accept(row);
                }
                catch (StopStreamingException ignored) {
                    return;
                }
            }
        }
    }

    private static AuditRow parseLine(String line, long lineNumber) {
        JsonNode node;
        try {
            node = JSON.readTree(line);
        }
        catch (JacksonException e) {
            throw new MalformedAuditLineException(lineNumber, "Invalid JSON: " + e.getOriginalMessage(), e);
        }
        if (node == null || !node.isObject()) {
            throw new MalformedAuditLineException(lineNumber, "Expected JSON object", null);
        }
        JsonNode seqNode = node.get("seq");
        if (seqNode == null || !seqNode.isIntegralNumber()) {
            throw new MalformedAuditLineException(lineNumber, "Missing or non-integer 'seq'", null);
        }
        long seq = seqNode.longValue();
        String id = requiredString(node, "id", lineNumber).toLowerCase(Locale.ROOT);
        Instant occurredAt = parseTimestamp(requiredString(node, "occurredAt", lineNumber), lineNumber);
        String eventType = requiredString(node, "eventType", lineNumber);
        String approvalId = optionalString(node, "approvalId");
        if (approvalId != null) {
            approvalId = approvalId.toLowerCase(Locale.ROOT);
        }
        String detailsRaw = requiredString(node, "detailsRaw", lineNumber);
        String prevHash = requiredString(node, "prevHash", lineNumber);
        String hash = requiredString(node, "hash", lineNumber);

        return new AuditRow(
                seq,
                id,
                occurredAt,
                eventType,
                optionalString(node, "agentId"),
                optionalString(node, "onBehalfOf"),
                optionalString(node, "sessionId"),
                optionalString(node, "correlationId"),
                optionalString(node, "tool"),
                optionalString(node, "argsHash"),
                optionalString(node, "decision"),
                optionalString(node, "risk"),
                optionalString(node, "ruleId"),
                optionalString(node, "policyVersion"),
                approvalId,
                optionalString(node, "actor"),
                detailsRaw,
                prevHash,
                hash);
    }

    private static String requiredString(JsonNode node, String field, long lineNumber) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isString()) {
            throw new MalformedAuditLineException(lineNumber, "Missing required string field '" + field + "'", null);
        }
        return value.asString();
    }

    private static String optionalString(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asString();
    }

    private static Instant parseTimestamp(String raw, long lineNumber) {
        try {
            return OffsetDateTime.parse(raw).toInstant().truncatedTo(ChronoUnit.MICROS);
        }
        catch (DateTimeParseException e) {
            throw new MalformedAuditLineException(lineNumber, "Invalid 'occurredAt' timestamp: " + raw, e);
        }
    }

    /** Thrown when an NDJSON line cannot be parsed as a valid audit export record. */
    public static final class MalformedAuditLineException extends RuntimeException {

        private final long lineNumber;

        MalformedAuditLineException(long lineNumber, String message, Throwable cause) {
            super("Line " + lineNumber + ": " + message, cause);
            this.lineNumber = lineNumber;
        }

        public long lineNumber() {
            return lineNumber;
        }
    }
}
