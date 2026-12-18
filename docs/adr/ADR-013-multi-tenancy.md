# ADR-013: Multi-tenant mode

Status: Accepted, 18 December 2026.

## Context

One Vetogate installation should be able to serve several teams or customers that must not see
or affect each other. Running one gateway per tenant works but multiplies operations; a shared
gateway needs clear isolation rules.

## Decisions

**1. The tenant comes from the token.**
- With `vetogate.tenancy.enabled=true`, every caller (agent or approver) must carry a known tenant
  in a JWT claim (`tenant` by default).
- A missing or unknown tenant gets 403 on every gateway endpoint.
- With tenancy off, the claim is ignored and nothing changes.

**2. Each tenant is declared in configuration.**
A tenant can have:
- its own policy file;
- the list of upstreams it may use;
- budget limits that replace the global ones.

The tenant ID format and the upstream names are checked at startup.

**3. Isolation per component:**
- **Policy**: `TenantPolicyRouter` picks the tenant's policy or the global one. Policy versions
  are prefixed `tenant:<id>/`.
- **Catalog**: upstreams that are not allowed are hidden, and calling them looks exactly like
  calling an unknown tool. Nothing about other tenants leaks.
- **Budget and loop breaker**: Redis keys include the tenant, so counters never mix. Circuit admin
  endpoints only see the caller's tenant.
- **Approvals**: new nullable `tenant_id` column (migration V3). Another tenant's approval is
  "not found". Slack approver entries use `<tenant>:<approver>`.
- **Audit**: one global hash chain, so verification is unchanged. Each entry for a tenant caller
  has `details.tenant`, and the event listing filters on it. Verification shows the size of the
  whole chain, so with tenancy on it also requires `vetogate:admin`.
- **UI**: shows the tenant next to the signed-in user.

**4. One chain, not one per tenant.**
Per-tenant chains would need a new hash format and verifier. One chain keeps the proof simple; a
tenant's view of it is a filter, not a separate proof.

## Consequences

- Tenants share the database, Redis and the gateway process. This is logical isolation, not
  physical isolation: a noisy tenant can still use CPU and connections.
- **When a tenant needs physical isolation**, run one Helm release per tenant instead of
  multi-tenant mode (added 19 December 2026): its own namespace, PostgreSQL database, Redis,
  policy, upstream credentials, NetworkPolicy and JWT audience, with `vetogate.tenancy.enabled`
  left off. Each release then has its own audit chain and its own resource limits. Both models can
  be mixed: small tenants share one multi-tenant release, a tenant with strict requirements gets
  its own.
- Upstreams are shared definitions. Two tenants that need different credentials for the same
  service need two upstream entries.
- Approvals created before V3 have no tenant and are invisible to tenant callers once tenancy is
  enabled.
