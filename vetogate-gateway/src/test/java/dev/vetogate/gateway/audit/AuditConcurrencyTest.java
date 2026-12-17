package dev.vetogate.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.support.PostgresTestConfig;
import dev.vetogate.gateway.support.RedisTestConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/**
 * Concurrency test: 20 threads appending 25 records each in parallel must produce a
 * strictly gapless sequence {@code 1..500} with a valid, non-forking hash chain.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({ PostgresTestConfig.class, RedisTestConfig.class })
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=10")
class AuditConcurrencyTest {

    private static final int THREADS = 20;

    private static final int APPENDS_PER_THREAD = 25;

    private static final int EXPECTED_TOTAL = THREADS * APPENDS_PER_THREAD;

    @Autowired
    AuditLog auditLog;

    @Autowired
    AuditVerifier auditVerifier;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    @AfterEach
    void resetAuditTable() {
        jdbc.sql("truncate table audit_events").update();
    }

    @Test
    void concurrentWritersProduceGaplessValidChain() throws Exception {
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<Long>>> futures = new ArrayList<>(THREADS);

        try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
            for (int t = 0; t < THREADS; t++) {
                int threadIndex = t;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for start latch");
                    }
                    List<Long> seqs = new ArrayList<>(APPENDS_PER_THREAD);
                    for (int i = 0; i < APPENDS_PER_THREAD; i++) {
                        CallerContext caller = new CallerContext(
                                "concurrent-agent-" + threadIndex,
                                "user-" + threadIndex,
                                "sess-" + threadIndex,
                                "corr-" + threadIndex + "-" + i);
                        AuditRecord record = auditLog.append(AuditEntry.fromCaller(
                                        AuditEventTypes.TOOL_CALL_FORWARDED, caller)
                                .tool("payments.get_balance")
                                .decision("ALLOW")
                                .risk("LOW")
                                .detail("thread", threadIndex)
                                .detail("iteration", i)
                                .build());
                        seqs.add(record.seq());
                    }
                    return seqs;
                }));
            }

            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            Set<Long> seenSeqs = new TreeSet<>();
            for (Future<List<Long>> future : futures) {
                seenSeqs.addAll(future.get(60, TimeUnit.SECONDS));
            }
            assertThat(seenSeqs).hasSize(EXPECTED_TOTAL);
            assertThat(seenSeqs.iterator().next()).isEqualTo(1L);
            long expected = 1L;
            for (Long seq : seenSeqs) {
                assertThat(seq).isEqualTo(expected++);
            }
        }

        AuditVerificationResult verification = auditVerifier.verify();
        assertThat(verification.valid()).isTrue();
        assertThat(verification.checked()).isEqualTo(EXPECTED_TOTAL);
        assertThat(verification.lastSeq()).isEqualTo(EXPECTED_TOTAL);
        assertThat(verification.headHash()).hasSize(64);
        assertThat(verification.brokenAt()).isNull();
    }
}
