package dev.vetogate.gateway.audit;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Paginated audit events response returned by {@code GET /api/audit/events}.
 *
 * @param events        matching audit events ordered newest first ({@code seq DESC})
 * @param nextBeforeSeq cursor for the next page, or {@code null} when no older events exist
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record AuditEventsPage(List<AuditEvent> events, Long nextBeforeSeq) {

    public AuditEventsPage {
        Objects.requireNonNull(events, "events");
        events = List.copyOf(events);
    }
}
