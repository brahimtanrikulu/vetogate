package dev.vetogate.gateway.audit;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import dev.vetogate.gateway.security.CallerContext;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Audit log query, chain verification, checkpoint, and NDJSON export REST API ({@code /api/audit}).
 * <p>
 * All endpoints require {@code SCOPE_vetogate:audit}.
 */
@RestController
@RequestMapping("/api/audit")
public class AuditController {

    private static final int EXPORT_BATCH_SIZE = 1000;

    private static final String NDJSON_CONTENT_TYPE = "application/x-ndjson";

    private final AuditRepository repository;

    private final AuditVerifier verifier;

    private final AuditCheckpointService checkpointService;

    private final JsonMapper jsonMapper;

    public AuditController(
            AuditRepository repository,
            AuditVerifier verifier,
            AuditCheckpointService checkpointService,
            JsonMapper jsonMapper) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        this.checkpointService = Objects.requireNonNull(checkpointService, "checkpointService");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    /** Searches audit events newest first with optional filters and cursor paging. */
    @GetMapping("/events")
    public AuditEventsPage events(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String agent,
            @RequestParam(required = false) String tool,
            @RequestParam(required = false) String approvalId,
            @RequestParam(required = false) String correlationId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Long beforeSeq,
            @RequestParam(required = false) Integer limit,
            @RequestAttribute(name = CallerContext.KEY, required = false) CallerContext caller) {
        String normalizedType = trimToNull(type);
        if (normalizedType != null && !AuditEventTypes.isKnown(normalizedType)) {
            throw new InvalidAuditQueryException("Unknown audit event type: " + normalizedType);
        }

        UUID parsedApprovalId = parseUuid(trimToNull(approvalId), "approvalId");
        Instant parsedFrom = parseIsoTimestamp(trimToNull(from), "from");
        Instant parsedTo = parseIsoTimestamp(trimToNull(to), "to");
        if (parsedFrom != null && parsedTo != null && parsedFrom.isAfter(parsedTo)) {
            throw new InvalidAuditQueryException("Parameter 'from' must not be after 'to'");
        }
        if (beforeSeq != null && beforeSeq <= 0L) {
            throw new InvalidAuditQueryException("Parameter 'beforeSeq' must be positive");
        }

        int resolvedLimit = limit == null ? AuditQuery.DEFAULT_LIMIT : limit;
        if (resolvedLimit < AuditQuery.MIN_LIMIT || resolvedLimit > AuditQuery.MAX_LIMIT) {
            throw new InvalidAuditQueryException(
                    "Parameter 'limit' must be between " + AuditQuery.MIN_LIMIT + " and " + AuditQuery.MAX_LIMIT);
        }

        AuditQuery query = new AuditQuery(
                normalizedType,
                trimToNull(agent),
                trimToNull(tool),
                parsedApprovalId,
                trimToNull(correlationId),
                parsedFrom,
                parsedTo,
                beforeSeq,
                resolvedLimit,
                caller == null ? null : caller.tenantId());
        return repository.search(query);
    }

    /** Verifies the entire audit hash chain from sequence 1 and reports any break. */
    @GetMapping("/verify")
    public AuditVerificationResult verify() {
        return verifier.verify();
    }

    /** Returns a checkpoint for the current chain head, or 404 when the chain is empty. */
    @GetMapping("/checkpoint")
    public AuditCheckpoint checkpoint() {
        return checkpointService.currentCheckpoint()
                .orElseThrow(() -> new AuditEmptyChainException("Audit chain is empty; no checkpoint available"));
    }

    /**
     * Streams audit records as NDJSON ({@code application/x-ndjson}) ordered by {@code seq ASC},
     * preserving {@code detailsRaw} verbatim for offline verification by {@code vetogate-audit-cli}.
     */
    @GetMapping("/export")
    public void export(@RequestParam(required = false) Long fromSeq, HttpServletResponse response) throws IOException {
        long startSeq = fromSeq == null ? 1L : fromSeq;
        if (startSeq < 1L) {
            throw new InvalidAuditQueryException("Parameter 'fromSeq' must be at least 1");
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(NDJSON_CONTENT_TYPE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        OutputStream outputStream = response.getOutputStream();
        long cursor = startSeq;
        while (true) {
            List<AuditRecord> batch = repository.findBatchFrom(cursor, EXPORT_BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            for (AuditRecord record : batch) {
                byte[] line = jsonMapper.writeValueAsBytes(record.toExportEvent());
                outputStream.write(line);
                outputStream.write('\n');
            }
            outputStream.flush();
            if (batch.size() < EXPORT_BATCH_SIZE) {
                break;
            }
            cursor = batch.getLast().seq() + 1L;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static UUID parseUuid(String value, String paramName) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        }
        catch (IllegalArgumentException e) {
            throw new InvalidAuditQueryException("Invalid UUID for parameter '" + paramName + "': " + value);
        }
    }

    private static Instant parseIsoTimestamp(String value, String paramName) {
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        }
        catch (DateTimeParseException e) {
            throw new InvalidAuditQueryException(
                    "Invalid ISO-8601 timestamp for parameter '" + paramName + "': " + value);
        }
    }
}
