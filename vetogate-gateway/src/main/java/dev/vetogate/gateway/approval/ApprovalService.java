package dev.vetogate.gateway.approval;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.vetogate.gateway.catalog.UpstreamToolCatalog;
import dev.vetogate.gateway.policy.Decision;
import dev.vetogate.gateway.security.CallerContext;
import dev.vetogate.gateway.upstream.UpstreamInvoker;
import io.modelcontextprotocol.modern.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * İnsan onayı (HITL) durum makinesi ve idempotent yürütme servisi.
 * <p>
 * Görevler ayrılığı (isteği başlatan ajan ya da {@code on_behalf_of} kullanıcısı kendi
 * kaydını onaylayamaz ve reddedemez), tek seferlik upstream yürütmesi ve zaman aşımı
 * işaretlemesi burada yönetilir.
 */
@Service
public class ApprovalService {

    private static final int MAX_LIST_LIMIT = 100;

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final ApprovalRepository repository;

    private final ApprovalProperties properties;

    private final ApprovalWebhookClient webhookClient;

    private final UpstreamInvoker upstreamInvoker;

    private final Clock clock;

    public ApprovalService(
            ApprovalRepository repository,
            ApprovalProperties properties,
            ApprovalWebhookClient webhookClient,
            UpstreamInvoker upstreamInvoker,
            Optional<Clock> clock) {
        this.repository = repository;
        this.properties = properties;
        this.webhookClient = webhookClient;
        this.upstreamInvoker = upstreamInvoker;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    /** Uygulama saatine göre şimdiki zamanı döner. */
    public Instant now() {
        return clock.instant();
    }

    /** Yeni bir {@code PENDING} onay kaydı oluşturur ve yapılandırılmışsa webhook bildirimi tetikler. */
    public Approval create(
            CallerContext caller,
            UpstreamToolCatalog.Entry entry,
            Map<String, Object> arguments,
            Decision decision) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.ttl());
        Approval approval = new Approval(
                UUID.randomUUID(),
                entry.definition().name(),
                entry.upstream(),
                entry.upstreamName(),
                arguments == null ? Map.of() : arguments,
                caller.agentId(),
                caller.onBehalfOf(),
                caller.sessionId(),
                caller.correlationId(),
                decision.policyVersion(),
                decision.ruleId(),
                ApprovalStatus.PENDING,
                now,
                expiresAt,
                null,
                null,
                null,
                ExecutionState.NOT_STARTED,
                null,
                null,
                0);
        repository.insert(approval);
        log.info("Onay kaydı oluşturuldu: approval_id={} tool={} agent={} on_behalf_of={} expires_at={} correlation={}",
                approval.id(), approval.tool(), approval.agentId(), approval.onBehalfOf(),
                approval.expiresAt(), approval.correlationId());
        webhookClient.notifyPending(approval);
        return approval;
    }

    /** Tek onay kaydını döner; yoksa {@link ApprovalNotFoundException} fırlatır. */
    public Approval findById(UUID id) {
        return repository.findById(id).orElseThrow(() -> new ApprovalNotFoundException(id));
    }

    /** Tek onay kaydını {@link Optional} olarak döner. */
    public Optional<Approval> findOptional(UUID id) {
        return repository.findById(id);
    }

    /** Duruma göre (veya tümü) en yeni 100 onay kaydını listeler. */
    public List<Approval> list(ApprovalStatus status) {
        return status == null
                ? repository.findAll(MAX_LIST_LIMIT)
                : repository.findByStatus(status, MAX_LIST_LIMIT);
    }

    /** {@code PENDING} kaydı onaylar; görevler ayrılığı ve koşullu geçiş kurallarını uygular. */
    public Approval approve(UUID id, String approver, String reason) {
        Approval current = findById(id);
        enforceSeparationOfDuties(current, approver, "onaylayamaz");

        String normalizedReason = (reason == null || reason.isBlank()) ? null : reason.trim();
        Instant now = clock.instant();
        int updated = repository.decide(id, current.version(), ApprovalStatus.APPROVED, approver, normalizedReason, now);
        if (updated == 0) {
            throw conflictException(id, now);
        }
        Approval decided = findById(id);
        log.info("Onay verildi: approval_id={} approver={} tool={} correlation={}",
                id, approver, decided.tool(), decided.correlationId());
        return decided;
    }

    /** {@code PENDING} kaydı reddeder; gerekçe zorunludur ve görevler ayrılığı geçerlidir. */
    public Approval reject(UUID id, String approver, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidApprovalRequestException("Red gerekçesi zorunludur");
        }
        Approval current = findById(id);
        enforceSeparationOfDuties(current, approver, "reddedemez");

        Instant now = clock.instant();
        int updated = repository.decide(id, current.version(), ApprovalStatus.REJECTED, approver, reason.trim(), now);
        if (updated == 0) {
            throw conflictException(id, now);
        }
        Approval decided = findById(id);
        log.info("Onay reddedildi: approval_id={} approver={} tool={} reason={} correlation={}",
                id, approver, decided.tool(), decided.decisionReason(), decided.correlationId());
        return decided;
    }

    /** Süresi dolan tüm {@code PENDING} kayıtlarını periyodik olarak {@code EXPIRED} yapar. */
    @Scheduled(fixedDelayString = "${vetogate.approval.expiry-check:30s}")
    public int expireDue() {
        int expired = repository.expireDue(clock.instant());
        if (expired > 0) {
            log.info("Süresi dolan {} onay kaydı EXPIRED olarak işaretlendi", expired);
        }
        else {
            log.debug("Süresi dolan onay kaydı yok");
        }
        return expired;
    }

    /**
     * Onaylanmış bir çağrıyı upstream'e en fazla bir kez iletir (idempotent yürütme).
     * <p>
     * Önce veritabanında {@code APPROVED + NOT_STARTED -> RUNNING} atomik geçişi denenir.
     * Kazanan çağrı yalnız kayıtta saklı {@code upstream}, {@code upstreamTool} ve
     * {@code arguments} değerleriyle upstream'i çağırır, sonucu {@code DONE} olarak kaydeder.
     * Sonraki çağrılar upstream'e gitmeden saklı sonucu döner.
     * <p>
     * <b>Fail-closed kuralı:</b> upstream hata verirse sonuç {@code isError=true} ile
     * {@code DONE} kaydedilir ve otomatik tekrar yapılmaz. Süreç çökmesi gibi bir nedenle
     * {@code RUNNING} durumunda kalan bir kayıt, çift yürütme riski yüzünden asla otomatik
     * olarak yeniden yürütülmez.
     */
    public McpSchema.CallToolResult executeOnce(Approval approval, CallerContext caller) {
        Instant now = clock.instant();
        int claimed = repository.claimForExecution(approval.id(), now);
        if (claimed == 1) {
            McpSchema.CallToolResult result = invokeUpstream(approval, caller);
            repository.completeExecution(approval.id(), result, clock.instant());
            log.info("Onaylı çağrı yürütüldü: approval_id={} tool={} isError={} correlation={}",
                    approval.id(), approval.tool(), Boolean.TRUE.equals(result.isError()), caller.correlationId());
            return result;
        }

        Approval current = repository.findById(approval.id()).orElse(null);
        if (current == null) {
            return errorResult("Onay bulunamadı");
        }
        if (current.execution() == ExecutionState.DONE) {
            return current.result() != null
                    ? current.result()
                    : errorResult("Onaylı çağrının saklı sonucu bulunamadı (approval_id: " + current.id() + ")");
        }
        if (current.execution() == ExecutionState.RUNNING) {
            return errorResult("Onaylı çağrı şu anda yürütülüyor; lütfen kısa süre sonra tekrar sorgulayın (approval_id: "
                    + current.id() + ")");
        }
        if (current.status() == ApprovalStatus.REJECTED) {
            return errorResult("Onaycı reddetti (approval_id: " + current.id() + "). Gerekçe: "
                    + current.decisionReason());
        }
        if (current.status() == ApprovalStatus.EXPIRED || !current.expiresAt().isAfter(now)) {
            return errorResult("Onay süresi doldu (approval_id: " + current.id() + ")");
        }
        return errorResult("Onay henüz yürütmeye uygun değil (approval_id: " + current.id()
                + ", durum: " + current.status() + ")");
    }

    private McpSchema.CallToolResult invokeUpstream(Approval approval, CallerContext caller) {
        try {
            McpSchema.CallToolOutcome outcome = upstreamInvoker.call(
                    caller, approval.upstream(), approval.upstreamTool(), approval.arguments());
            if (outcome instanceof McpSchema.CallToolResult callResult) {
                return callResult;
            }
            // Çok turlu InputRequiredResult onaylı yürütmede desteklenmez; tekrar denenmez.
            log.warn("Onaylı çağrı ek girdi istedi; desteklenmiyor: approval_id={} tool={}",
                    approval.id(), approval.tool());
            return errorResult("Onaylı çağrı ek girdi istedi; desteklenmiyor (approval_id: " + approval.id() + ")");
        }
        catch (RuntimeException e) {
            log.warn("Onaylı çağrı yürütülürken upstream '{}' hata verdi: approval_id={} hata={}",
                    approval.upstream(), approval.id(), e.toString());
            return errorResult("Onaylı çağrı yürütülemedi: upstream '" + approval.upstream()
                    + "' hata verdi (approval_id: " + approval.id() + "). Korelasyon: " + caller.correlationId());
        }
    }

    private static void enforceSeparationOfDuties(Approval approval, String approver, String action) {
        if (approver == null || approver.isBlank()) {
            throw new SeparationOfDutiesException("Onaylayan kimliği bulunamadı");
        }
        if (approver.equals(approval.agentId())) {
            throw new SeparationOfDutiesException(
                    "Görevler ayrılığı ihlali: çağrıyı yapan ajan kendi talebini " + action);
        }
        if (approval.onBehalfOf() != null && approver.equals(approval.onBehalfOf())) {
            throw new SeparationOfDutiesException(
                    "Görevler ayrılığı ihlali: adına işlem yapılan kullanıcı kendi talebini " + action);
        }
    }

    private ApprovalConflictException conflictException(UUID id, Instant now) {
        Approval latest = repository.findById(id).orElse(null);
        if (latest == null) {
            return new ApprovalConflictException("Onay kaydı artık mevcut değil: " + id);
        }
        ApprovalStatus effectiveStatus = (latest.status() == ApprovalStatus.PENDING && !latest.expiresAt().isAfter(now))
                ? ApprovalStatus.EXPIRED
                : latest.status();
        return new ApprovalConflictException(
                "Onay kaydı karara bağlanamaz; güncel durum: " + effectiveStatus);
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        return McpSchema.CallToolResult.builder()
                .addContent(McpSchema.TextContent.builder(message).build())
                .isError(true)
                .build();
    }
}
