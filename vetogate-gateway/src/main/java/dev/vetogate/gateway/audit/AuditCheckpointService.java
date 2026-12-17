package dev.vetogate.gateway.audit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Produces and periodically persists signed or unsigned chain-head checkpoints.
 */
@Service
public class AuditCheckpointService {

    private static final Logger log = LoggerFactory.getLogger(AuditCheckpointService.class);

    private final AuditRepository repository;

    private final AuditProperties properties;

    private final JsonMapper jsonMapper;

    private final Clock clock;

    private final Object fileLock = new Object();

    public AuditCheckpointService(
            AuditRepository repository,
            AuditProperties properties,
            JsonMapper jsonMapper,
            Optional<Clock> clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.clock = clock.orElse(Clock.systemUTC());
    }

    /** Builds a checkpoint for the current chain head, or returns empty if the chain has no records. */
    public Optional<AuditCheckpoint> currentCheckpoint() {
        return repository.findHead().map(head -> {
            Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            String signature = properties.checkpoint().hasSecret()
                    ? AuditHash.signCheckpoint(properties.checkpoint().secret(), head.seq(), head.hash(), createdAt)
                    : null;
            return new AuditCheckpoint(head.seq(), head.hash(), head.occurredAt(), createdAt, signature);
        });
    }

    /**
     * Periodically appends the current chain head as one JSON line to {@code vetogate.audit.checkpoint.file}.
     * Skips silently when no file is configured or the audit chain is empty.
     */
    @Scheduled(fixedDelayString = "${vetogate.audit.checkpoint.interval:1h}")
    public Optional<AuditCheckpoint> writeCheckpoint() {
        if (!properties.checkpoint().hasFile()) {
            return Optional.empty();
        }
        Optional<AuditCheckpoint> maybeCheckpoint = currentCheckpoint();
        if (maybeCheckpoint.isEmpty()) {
            log.debug("Skipping audit checkpoint write because the audit chain is empty");
            return Optional.empty();
        }
        AuditCheckpoint checkpoint = maybeCheckpoint.get();
        Path target = Path.of(properties.checkpoint().file());
        try {
            synchronized (fileLock) {
                Path parent = target.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                String line = jsonMapper.writeValueAsString(checkpoint) + "\n";
                Files.writeString(
                        target,
                        line,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            }
            log.info("Wrote audit checkpoint: seq={} hash={} file={}", checkpoint.seq(), checkpoint.hash(), target);
            return Optional.of(checkpoint);
        }
        catch (IOException | RuntimeException e) {
            log.error("Failed to write audit checkpoint to {}: {}", target, e.toString(), e);
            return Optional.empty();
        }
    }
}
