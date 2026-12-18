alter table approvals
    add column tenant_id text;

create index idx_approvals_tenant_status_created_at
    on approvals (tenant_id, status, created_at desc);

create index idx_audit_events_tenant
    on audit_events ((cast(details as jsonb) ->> 'tenant'), seq desc);
