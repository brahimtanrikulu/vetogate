package dev.vetogate.auditcli;

import java.util.function.Consumer;

/** Source of audit records streamed in ascending sequence order. */
@FunctionalInterface
public interface AuditSource {

    /**
     * Streams all audit records to {@code consumer} until exhausted or {@code consumer}
     * requests early termination by throwing {@link StopStreamingException}.
     */
    void stream(Consumer<AuditRow> consumer) throws Exception;

    /** Internal control-flow signal used to stop streaming at the first detected chain break. */
    final class StopStreamingException extends RuntimeException {

        StopStreamingException() {
            super(null, null, false, false);
        }
    }
}
