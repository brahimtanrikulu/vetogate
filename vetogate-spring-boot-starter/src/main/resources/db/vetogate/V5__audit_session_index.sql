create index idx_audit_events_session_id
    on audit_events (session_id, seq desc)
    where session_id is not null;
