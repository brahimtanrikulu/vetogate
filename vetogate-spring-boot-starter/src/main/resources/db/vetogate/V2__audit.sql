create table audit_events (
    seq bigint primary key,
    id uuid not null unique,
    occurred_at timestamptz not null,
    event_type text not null,
    agent_id text,
    on_behalf_of text,
    session_id text,
    correlation_id text,
    tool text,
    args_hash text,
    decision text,
    risk text,
    rule_id text,
    policy_version text,
    approval_id uuid,
    actor text,
    details text not null,
    prev_hash text not null,
    hash text not null
);

create index idx_audit_events_event_type on audit_events (event_type, seq desc);
create index idx_audit_events_agent_id on audit_events (agent_id, seq desc);
create index idx_audit_events_tool on audit_events (tool, seq desc);
create index idx_audit_events_approval_id on audit_events (approval_id) where approval_id is not null;
create index idx_audit_events_correlation_id on audit_events (correlation_id) where correlation_id is not null;
create index idx_audit_events_occurred_at on audit_events (occurred_at desc);

create or replace function audit_events_reject_mutation()
returns trigger
language plpgsql
as $$
begin
    raise exception 'audit_events is append-only';
end;
$$;

create trigger trg_audit_events_append_only
    before update or delete on audit_events
    for each row
    execute function audit_events_reject_mutation();
