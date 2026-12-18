create table approvals (
    id uuid primary key,
    tool text not null,
    upstream text not null,
    upstream_tool text not null,
    arguments jsonb not null,
    agent_id text not null,
    on_behalf_of text,
    session_id text not null,
    correlation_id text not null,
    policy_version text not null,
    rule_id text,
    status text not null check (status in ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED')),
    created_at timestamptz not null,
    expires_at timestamptz not null,
    decided_at timestamptz,
    decided_by text,
    decision_reason text,
    execution text not null default 'NOT_STARTED' check (execution in ('NOT_STARTED', 'RUNNING', 'DONE')),
    result jsonb,
    executed_at timestamptz,
    version integer not null default 0
);

create index idx_approvals_status_expires_at on approvals (status, expires_at);
create index idx_approvals_agent_id on approvals (agent_id);
