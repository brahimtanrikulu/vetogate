package dev.vetogate.gateway.approval;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import io.modelcontextprotocol.modern.McpSchema;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * {@link ApprovalRepository} durum geçişleri ve optimistic locking doğrulamaları (Testcontainers Postgres).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class ApprovalRepositoryTest {

    @Autowired
    ApprovalRepository repository;

    @Test
    void pendingTransitionsToApprovedAndRejected() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Approval forApprove = newPending(now, now.plusSeconds(600));
        Approval forReject = newPending(now, now.plusSeconds(600));
        repository.insert(forApprove);
        repository.insert(forReject);

        Instant decidedAt = now.plusSeconds(10);
        assertThat(repository.decide(forApprove.id(), 0, ApprovalStatus.APPROVED, "mehmet", "uygun", decidedAt))
                .isEqualTo(1);
        assertThat(repository.decide(forReject.id(), 0, ApprovalStatus.REJECTED, "zeynep", "yüksek tutar", decidedAt))
                .isEqualTo(1);

        Approval approved = repository.findById(forApprove.id()).orElseThrow();
        assertThat(approved.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approved.decidedBy()).isEqualTo("mehmet");
        assertThat(approved.decisionReason()).isEqualTo("uygun");
        assertThat(approved.decidedAt()).isEqualTo(decidedAt);
        assertThat(approved.version()).isEqualTo(1);

        Approval rejected = repository.findById(forReject.id()).orElseThrow();
        assertThat(rejected.status()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(rejected.decidedBy()).isEqualTo("zeynep");
        assertThat(rejected.decisionReason()).isEqualTo("yüksek tutar");
        assertThat(rejected.decidedAt()).isEqualTo(decidedAt);
        assertThat(rejected.version()).isEqualTo(1);
    }

    @Test
    void invalidTransitionsReturnZeroRows() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        // APPROVED -> REJECTED reddedilir.
        Approval approved = newPending(now, now.plusSeconds(600));
        repository.insert(approved);
        assertThat(repository.decide(approved.id(), 0, ApprovalStatus.APPROVED, "mehmet", null, now.plusSeconds(5)))
                .isEqualTo(1);
        assertThat(repository.decide(approved.id(), 1, ApprovalStatus.REJECTED, "mehmet", "vazgeçtim", now.plusSeconds(6)))
                .isZero();
        assertThat(repository.findById(approved.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.APPROVED);

        // REJECTED -> APPROVED reddedilir.
        Approval rejected = newPending(now, now.plusSeconds(600));
        repository.insert(rejected);
        assertThat(repository.decide(rejected.id(), 0, ApprovalStatus.REJECTED, "mehmet", "hayır", now.plusSeconds(5)))
                .isEqualTo(1);
        assertThat(repository.decide(rejected.id(), 1, ApprovalStatus.APPROVED, "mehmet", "pardon", now.plusSeconds(6)))
                .isZero();
        assertThat(repository.findById(rejected.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.REJECTED);

        // EXPIRED -> APPROVED reddedilir.
        Approval expired = newPending(now.minusSeconds(120), now.minusSeconds(60));
        repository.insert(expired);
        repository.expireDue(now);
        assertThat(repository.findById(expired.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.EXPIRED);
        assertThat(repository.decide(expired.id(), 1, ApprovalStatus.APPROVED, "mehmet", null, now.minusSeconds(90)))
                .isZero();
        assertThat(repository.decide(expired.id(), 0, ApprovalStatus.APPROVED, "mehmet", null, now.minusSeconds(90)))
                .isZero();
        assertThat(repository.findById(expired.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.EXPIRED);
    }

    @Test
    void wrongVersionReturnsZeroRows() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Approval pending = newPending(now, now.plusSeconds(600));
        repository.insert(pending);

        assertThat(repository.decide(pending.id(), 99, ApprovalStatus.APPROVED, "mehmet", null, now.plusSeconds(1)))
                .isZero();

        Approval unchanged = repository.findById(pending.id()).orElseThrow();
        assertThat(unchanged.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(unchanged.version()).isZero();
    }

    @Test
    void approvingExpiredPendingRecordReturnsZeroRows() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Approval pending = newPending(base, base.plusSeconds(60));
        repository.insert(pending);

        // Tam sınırda ve sonrasında onay reddedilir (expires_at > now).
        assertThat(repository.decide(pending.id(), 0, ApprovalStatus.APPROVED, "mehmet", null, base.plusSeconds(60)))
                .isZero();
        assertThat(repository.decide(pending.id(), 0, ApprovalStatus.APPROVED, "mehmet", null, base.plusSeconds(120)))
                .isZero();
        assertThat(repository.findById(pending.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.PENDING);
    }

    @Test
    void expireDueOnlyTransitionsPastDuePendingRecords() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Approval duePending = newPending(base.minusSeconds(200), base.minusSeconds(10));
        Approval futurePending = newPending(base, base.plusSeconds(3600));
        Approval alreadyApproved = newPending(base.minusSeconds(200), base.minusSeconds(10));
        Approval alreadyRejected = newPending(base.minusSeconds(200), base.minusSeconds(10));

        repository.insert(duePending);
        repository.insert(futurePending);
        repository.insert(alreadyApproved);
        repository.insert(alreadyRejected);

        // Onay ve red süresi dolmadan önce gerçekleşmiş gibi işlenir.
        assertThat(repository.decide(alreadyApproved.id(), 0, ApprovalStatus.APPROVED, "mehmet", null, base.minusSeconds(100)))
                .isEqualTo(1);
        assertThat(repository.decide(alreadyRejected.id(), 0, ApprovalStatus.REJECTED, "mehmet", "ret", base.minusSeconds(100)))
                .isEqualTo(1);

        int expired = repository.expireDue(base);
        assertThat(expired).isGreaterThanOrEqualTo(1);

        assertThat(repository.findById(duePending.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.EXPIRED);
        assertThat(repository.findById(futurePending.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(repository.findById(alreadyApproved.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(repository.findById(alreadyRejected.id()).orElseThrow().status()).isEqualTo(ApprovalStatus.REJECTED);
    }

    @Test
    void claimAndCompleteExecutionRoundTripsCallToolResult() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Approval pending = newPending(now, now.plusSeconds(600));
        repository.insert(pending);
        assertThat(repository.decide(pending.id(), 0, ApprovalStatus.APPROVED, "mehmet", "tamam", now.plusSeconds(1)))
                .isEqualTo(1);

        assertThat(repository.claimForExecution(pending.id(), now.plusSeconds(2))).isEqualTo(1);
        assertThat(repository.claimForExecution(pending.id(), now.plusSeconds(2))).isZero();

        McpSchema.CallToolResult expectedResult = McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder("İade yapıldı: ACC-REPO 5000.0").build())
                .structuredContent(Map.of("ok", true, "amount", 5000))
                .isError(false)
                .build();
        Instant executedAt = now.plusSeconds(3);
        assertThat(repository.completeExecution(pending.id(), expectedResult, executedAt)).isEqualTo(1);

        Approval completed = repository.findById(pending.id()).orElseThrow();
        assertThat(completed.execution()).isEqualTo(ExecutionState.DONE);
        assertThat(completed.executedAt()).isEqualTo(executedAt);
        assertThat(completed.result()).isNotNull();
        assertThat(completed.result().isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(completed.result().content()).hasSize(1);
        assertThat(((McpSchema.TextContent) completed.result().content().getFirst()).text())
                .isEqualTo("İade yapıldı: ACC-REPO 5000.0");
    }

    private static Approval newPending(Instant createdAt, Instant expiresAt) {
        return new Approval(
                UUID.randomUUID(),
                "payments.refund_payment",
                "payments",
                "refund_payment",
                Map.of("accountId", "ACC-REPO", "amount", 5000),
                "test-agent",
                "ayse",
                "session-repo-01",
                UUID.randomUUID().toString(),
                "2026-12-17.test@1234567890ab",
                "high-value-refund",
                ApprovalStatus.PENDING,
                createdAt,
                expiresAt,
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);
    }
}
