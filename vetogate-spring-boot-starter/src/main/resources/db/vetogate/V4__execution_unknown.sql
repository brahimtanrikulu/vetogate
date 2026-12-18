alter table approvals
    drop constraint if exists approvals_execution_check;

alter table approvals
    add constraint approvals_execution_check
        check (execution in ('NOT_STARTED', 'RUNNING', 'DONE', 'UNKNOWN'));

alter table approvals
    add column execution_started_at timestamptz;

create index idx_approvals_execution_running
    on approvals (execution_started_at)
    where execution = 'RUNNING';
