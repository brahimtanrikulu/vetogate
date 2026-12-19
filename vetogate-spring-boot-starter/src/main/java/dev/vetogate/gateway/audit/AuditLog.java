package dev.vetogate.gateway.audit;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import dev.vetogate.gateway.common.CanonicalHash;
import dev.vetogate.gateway.observability.VetogateObservations;
import io.micrometer.observation.Observation;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single-writer hash-chained audit log service.
 * <p>
 * Each {@link #append(AuditEntry)} executes in a transaction guarded by a PostgreSQL
 * transaction-scoped advisory lock ({@code pg_advisory_xact_lock}) so concurrent writers
 * always produce a strictly sequential, gapless, non-forking hash chain.
 */
@Service
public class AuditLog {

    /** Fixed 64-bit advisory lock key ("VGA1AUDI" in ASCII) for serializing chain appends. */
    static final long CHAIN_LOCK_KEY = 0x56474131_41554449L;

    private final AuditRepository repository;

    private final Clock clock;

    private final VetogateObservations observations;

    @Autowired
    public AuditLog(AuditRepository repository, Optional<Clock> clock, VetogateObservations observations) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.clock = clock.orElse(Clock.systemUTC());
        this.observations = Objects.requireNonNull(observations, "observations");
    }

    public AuditLog(AuditRepository repository, Optional<Clock> clock) {
        this(repository, clock, VetogateObservations.noop());
    }

    /**
     * Appends an audit entry to the hash chain in a serialized transaction.
     *
     * @param entry event payload to persist
     * @return the persisted, hashed {@link AuditRecord}
     */
    @Transactional
    public AuditRecord append(AuditEntry entry) {
        Objects.requireNonNull(entry, "entry");
        Observation observation = observations.auditAppend(entry.eventType());
        return observation.observe(() -> {
            repository.acquireChainLock(CHAIN_LOCK_KEY);

            Optional<AuditRepository.ChainHead> head = repository.findHead();
            long nextSeq = head.map(h -> h.seq() + 1L).orElse(1L);
            String prevHash = head.map(AuditRepository.ChainHead::hash).orElse(AuditHash.GENESIS_PREV_HASH);

            UUID id = UUID.randomUUID();
            Instant occurredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            String detailsRaw = CanonicalHash.canonicalJson(entry.details());

            String hash = AuditHash.computeHash(
                    nextSeq,
                    id,
                    occurredAt,
                    entry.eventType(),
                    entry.agentId(),
                    entry.onBehalfOf(),
                    entry.sessionId(),
                    entry.correlationId(),
                    entry.tool(),
                    entry.argsHash(),
                    entry.decision(),
                    entry.risk(),
                    entry.ruleId(),
                    entry.policyVersion(),
                    entry.approvalId(),
                    entry.actor(),
                    detailsRaw,
                    prevHash);

            AuditRecord record = new AuditRecord(
                    nextSeq,
                    id,
                    occurredAt,
                    entry.eventType(),
                    entry.agentId(),
                    entry.onBehalfOf(),
                    entry.sessionId(),
                    entry.correlationId(),
                    entry.tool(),
                    entry.argsHash(),
                    entry.decision(),
                    entry.risk(),
                    entry.ruleId(),
                    entry.policyVersion(),
                    entry.approvalId(),
                    entry.actor(),
                    detailsRaw,
                    prevHash,
                    hash);

            repository.insert(record);
            return record;
        });
    }

    /**
     * Returns the newest events of the given types in one gateway session at or before {@code before},
     * newest first. Used to show approvers what an agent did earlier in the same session.
     */
    public List<AuditEvent> sessionActivity(
            String sessionId, String tenant, Instant before, Set<String> types, int limit) {
        return repository.findSessionActivity(sessionId, tenant, before, types, limit);
    }
}
