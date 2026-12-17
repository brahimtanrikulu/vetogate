package dev.vetogate.auditcli;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parser for JSON-lines checkpoint files produced by {@code AuditCheckpointService}.
 */
public final class CheckpointFile {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CheckpointFile() {
    }

    /** Reads all non-blank checkpoint JSON lines from {@code path}. */
    public static List<Checkpoint> read(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        List<Checkpoint> checkpoints = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            long lineNumber = 0L;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                checkpoints.add(parseLine(line, lineNumber));
            }
        }
        return List.copyOf(checkpoints);
    }

    private static Checkpoint parseLine(String line, long lineNumber) {
        JsonNode node;
        try {
            node = JSON.readTree(line);
        }
        catch (JacksonException e) {
            throw new InvalidCheckpointException(
                    "Checkpoint line " + lineNumber + ": invalid JSON (" + e.getOriginalMessage() + ")", e);
        }
        if (node == null || !node.isObject()) {
            throw new InvalidCheckpointException("Checkpoint line " + lineNumber + ": expected JSON object", null);
        }
        JsonNode seqNode = node.get("seq");
        if (seqNode == null || !seqNode.isIntegralNumber() || seqNode.longValue() < 1L) {
            throw new InvalidCheckpointException(
                    "Checkpoint line " + lineNumber + ": missing or invalid 'seq'", null);
        }
        String hash = requiredString(node, "hash", lineNumber);
        String createdAtRaw = requiredString(node, "createdAt", lineNumber);
        JsonNode sigNode = node.get("signature");
        String signature = (sigNode == null || sigNode.isNull()) ? null : sigNode.asString();
        return new Checkpoint(lineNumber, seqNode.longValue(), hash, createdAtRaw, signature);
    }

    private static String requiredString(JsonNode node, String field, long lineNumber) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isString()) {
            throw new InvalidCheckpointException(
                    "Checkpoint line " + lineNumber + ": missing required string field '" + field + "'", null);
        }
        return value.asString();
    }

    /** Single parsed checkpoint line. */
    public record Checkpoint(long lineNumber, long seq, String hash, String createdAtRaw, String signature) {

        public Checkpoint {
            Objects.requireNonNull(hash, "hash");
            Objects.requireNonNull(createdAtRaw, "createdAtRaw");
        }
    }

    /** Thrown when a checkpoint file contains malformed JSON or missing required fields. */
    public static final class InvalidCheckpointException extends RuntimeException {

        InvalidCheckpointException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
