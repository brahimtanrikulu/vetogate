# Local chart test with kind

Installs the chart on a local [kind](https://kind.sigs.k8s.io/) cluster together with demo
PostgreSQL, Redis, demo-payments and the demo identity provider, then runs the demo agent as a Job.
Everything stays on this machine; port-forwards bind to `127.0.0.1` only.
All secrets in these files are public demo values. **Never use them in production.**

Files:
- `infra.yaml`: demo Secrets, PostgreSQL, Redis, demo-payments, demo IdP.
- `values-kind.yaml`: chart values (two replicas, OIDC, PII masking, PDB, NetworkPolicy, the
  bundled demo customer database as a stdio upstream through `extraEnv`).
- `demo-agent-job.yaml`: the demo agent with client-credentials tokens from the demo IdP.

## Run

```bash
# Build the images from the repository root.
docker compose -f compose.yaml -f compose.oidc.yaml build gateway demo-payments demo-agent idp

kind create cluster --name vetogate
for image in vetogate/gateway:dev vetogate/demo-payments:dev vetogate/demo-idp:dev vetogate/demo-agent:dev; do
  kind load docker-image --name vetogate "$image"
done

kubectl create namespace vetogate-demo
kubectl -n vetogate-demo apply -f deploy/helm/kind/infra.yaml
kubectl -n vetogate-demo wait --for=condition=available deploy --all --timeout=300s

helm install vetogate deploy/helm/vetogate -n vetogate-demo \
  -f deploy/helm/kind/values-kind.yaml --wait --timeout 5m
helm test vetogate -n vetogate-demo

kubectl -n vetogate-demo apply -f deploy/helm/kind/demo-agent-job.yaml
kubectl -n vetogate-demo logs -f job/demo-agent
```

The demo IdP always issues tokens with issuer `http://localhost:9000`, so approvers reach both
services through port-forwards:

```bash
kubectl -n vetogate-demo port-forward --address 127.0.0.1 svc/vetogate 8080:80
kubectl -n vetogate-demo port-forward --address 127.0.0.1 svc/idp 9000:9000
```

Open `http://localhost:8080/approvals/`, choose **Sign in with your company account** and sign in as
`mehmet` / `mehmet`. Reject the injected refund (ACC-9, 5000) and approve the 1500 refund.
The agent's "Manual reset" step fails with HTTP 401 here: it uses local dev-login tokens, which the
chart never accepts.

## Clean up

```bash
helm uninstall vetogate -n vetogate-demo
kind delete cluster --name vetogate
```

## Result (19 December 2026, kind v0.33.0, Kubernetes from kindest/node, Helm 4.3.3)

- `helm lint --strict` and `helm install --wait` passed; both replicas became ready; `helm test`
  passed.
- First install failed with `CreateContainerConfigError`: the image used a named user, so the
  kubelet could not verify `runAsNonRoot`. Fixed by a numeric `USER 10001:10001` in the Dockerfile
  and explicit `runAsUser`/`runAsGroup` in the chart.
- NetworkPolicy is enforced: the gateway reaches the IdP and demo-payments, while the Kubernetes
  API and the internet time out.
- Demo agent: catalog from both upstreams (HTTP payments, stdio database), PII masked, injected
  refund held and rejected in the UI, 1500 refund approved and executed, loop breaker tripped on
  call 5.
- Audit chain intact (20 records) before and after `kubectl rollout restart`; the approver's SSO
  session survived the restart.
