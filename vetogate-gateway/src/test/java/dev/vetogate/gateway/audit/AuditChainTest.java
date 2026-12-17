package dev.vetogate.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.vetogate.gateway.audit.AuditVerificationResult.ChainBreak;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Verifies hash-chain append integrity, append-only DB trigger protection, and tamper detection
 * across UPDATE, DELETE, and coordinated hash/prev_hash rewriting.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
class AuditChainTest {

    @Autowired
    AuditLog auditLog;

    @Autowired
    AuditVerifier auditVerifier;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    @AfterEach
    void resetAuditTable() {
        jdbc.sql("alter table audit_events enable trigger trg_audit_events_append_only").update();
        jdbc.sql("truncate table audit_events").update();
    }

    @Test
    void appendsRecordsInSequenceAndVerifiesValidChain() {
        List<AuditRecord> appended = appendSampleChain(5);

        assertThat(appended.getFirst().seq()).isEqualTo(1L);
        assertThat(appended.getFirst().prevHash()).isEqualTo(AuditHash.GENESIS_PREV_HASH);
        for (int i = 1; i < appended.size(); i++) {
            assertThat(appended.get(i).seq()).isEqualTo(i + 1L);
            assertThat(appended.get(i).prevHash()).isEqualTo(appended.get(i - 1).hash());
        }

        AuditVerificationResult result = auditVerifier.verify();
        assertThat(result.valid()).isTrue();
        assertThat(result.checked()).isEqualTo(5L);
        assertThat(result.lastSeq()).isEqualTo(5L);
        assertThat(result.headHash()).isEqualTo(appended.getLast().hash());
        assertThat(result.brokenAt()).isNull();
        assertThat(result.verifiedAt()).isNotNull();
    }

    @Test
    void appendOnlyTriggerRejectsDirectUpdateAndDelete() {
        appendSampleChain(2);

        assertThatThrownBy(() -> jdbc.sql("update audit_events set agent_id = 'evil' where seq = 1").update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("audit_events is append-only");

        assertThatThrownBy(() -> jdbc.sql("delete from audit_events where seq = 2").update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("audit_events is append-only");
    }

    @Test
    void tamperingAgentIdIsDetectedAsHashMismatchAtTamperedSeq() {
        appendSampleChain(5);

        disableTrigger();
        jdbc.sql("update audit_events set agent_id = 'tampered-agent' where seq = 3").update();
        enableTrigger();

        AuditVerificationResult result = auditVerifier.verify();
        assertThat(result.valid()).isFalse();
        assertThat(result.brokenAt()).isNotNull();
        assertThat(result.brokenAt().seq()).isEqualTo(3L);
        assertThat(result.brokenAt().reason()).isEqualTo(ChainBreak.REASON_HASH_MISMATCH);
        assertThat(result.brokenAt().expected()).isNotEqualTo(result.brokenAt().actual());
    }

    @Test
    void deletingMiddleRowIsDetectedAsSeqGapAtDeletedSeq() {
        appendSampleChain(5);

        disableTrigger();
        jdbc.sql("delete from audit_events where seq = 3").update();
        enableTrigger();

        AuditVerificationResult result = auditVerifier.verify();
        assertThat(result.valid()).isFalse();
        assertThat(result.brokenAt()).isNotNull();
        assertThat(result.brokenAt().seq()).isEqualTo(3L);
        assertThat(result.brokenAt().reason()).isEqualTo(ChainBreak.REASON_SEQ_GAP);
        assertThat(result.brokenAt().expected()).isEqualTo("3");
        assertThat(result.brokenAt().actual()).isEqualTo("4");
    }

    @Test
    void rewritingRowHashAndNextPrevHashTogetherIsStillDetected() {
        appendSampleChain(5);
        String fakeHash = "a".repeat(64);

        disableTrigger();
        jdbc.sql("update audit_events set hash = :fake where seq = 3")
                .param("fake", fakeHash)
                .update();
        jdbc.sql("update audit_events set prev_hash = :fake where seq = 4")
                .param("fake", fakeHash)
                .update();
        enableTrigger();

        AuditVerificationResult result = auditVerifier.verify();
        assertThat(result.valid()).isFalse();
        assertThat(result.brokenAt()).isNotNull();
        assertThat(result.brokenAt().seq()).isEqualTo(3L);
        assertThat(result.brokenAt().reason()).isEqualTo(ChainBreak.REASON_HASH_MISMATCH);
        assertThat(result.brokenAt().actual()).isEqualTo(fakeHash);
    }

    @Test
    void tamperingPrevHashOnlyIsDetectedAsPrevHashMismatch() {
        List<AuditRecord> appended = appendSampleChain(3);
        String bogusPrevHash = "b".repeat(64);

        disableTrigger();
        jdbc.sql("update audit_events set prev_hash = :bogus where seq = 2")
                .param("bogus", bogusPrevHash)
                .update();
        enableTrigger();

        AuditVerificationResult result = auditVerifier.verify();
        assertThat(result.valid()).isFalse();
        assertThat(result.brokenAt()).isNotNull();
        assertThat(result.brokenAt().seq()).isEqualTo(2L);
        assertThat(result.brokenAt().reason()).isEqualTo(ChainBreak.REASON_PREV_HASH_MISMATCH);
        assertThat(result.brokenAt().expected()).isEqualTo(appended.get(0).hash());
        assertThat(result.brokenAt().actual()).isEqualTo(bogusPrevHash);
    }

    private List<AuditRecord> appendSampleChain(int count) {
        List<AuditRecord> records = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            CallerContext caller = new CallerContext(
                    "agent-" + i,
                    i % 2 == 0 ? null : "user-" + i,
                    "session-" + i,
                    "corr-" + i);
            AuditEntry.Builder builder = AuditEntry.fromCaller(AuditEventTypes.TOOL_CALL_FORWARDED, caller)
                    .tool("payments.get_balance")
                    .argsHash(String.format("%064x", i))
                    .decision("ALLOW")
                    .risk("LOW")
                    .ruleId("read-only")
                    .policyVersion("2026-12-18.test@abcdef123456")
                    .detail("index", i)
                    .detail("note", "UTF-8 check: işlem-" + i);
            if (i == 2) {
                builder.approvalId(UUID.randomUUID()).actor("approver-1");
            }
            records.add(auditLog.append(builder.build()));
        }
        return records;
    }

    private void disableTrigger() {
        jdbc.sql("alter table audit_events disable trigger trg_audit_events_append_only").update();
    }

    private void enableTrigger() {
        jdbc.sql("alter table audit_events enable trigger trg_audit_events_append_only").update();
    }
}
