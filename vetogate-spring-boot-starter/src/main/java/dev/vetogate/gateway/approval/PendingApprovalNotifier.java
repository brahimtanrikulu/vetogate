package dev.vetogate.gateway.approval;

/**
 * Notification hook invoked after a new {@code PENDING} approval record is persisted.
 * <p>
 * Implementations must be non-blocking and failure-tolerant so notification problems never
 * disrupt the approval flow.
 */
@FunctionalInterface
public interface PendingApprovalNotifier {

    /** Sends an asynchronous notification for a newly created {@code PENDING} approval. */
    void notifyPending(Approval approval);
}
