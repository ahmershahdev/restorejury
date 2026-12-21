# Install RestoreJury

## Prerequisites

- Kubernetes 1.30 or later with a CNI that enforces ingress and egress NetworkPolicy
- A default StorageClass capable of provisioning a 2 GiB ReadWriteOnce volume for each active restore
- Helm 4.3.3 or compatible, with cluster administrator access for the chart's CRDs, RBAC and admission policy
- A reachable PostgreSQL evidence database and database credentials that can run Flyway migrations
- A restricted S3-compatible backup account with read access to the objects being tested

For a disposable local example, use [the kind demo](demo.md).

## Prepare credentials

Create a dedicated operator namespace. The workload pods in the chart satisfy the restricted Pod Security profile.

```sh
kubectl create namespace restorejury-system
kubectl label namespace restorejury-system pod-security.kubernetes.io/enforce=restricted
```

Prepare an API configuration file with restrictive filesystem permissions and the following environment entries.
Use distinct, randomly generated tokens of at least 32 characters.

| Entry | Value |
| --- | --- |
| `SPRING_DATASOURCE_URL` | JDBC URL of the evidence PostgreSQL database |
| `SPRING_DATASOURCE_USERNAME` | Evidence database user |
| `SPRING_DATASOURCE_PASSWORD` | Evidence database password |
| `RESTOREJURY_INGEST_TOKEN` | Token shared with the operator |
| `RESTOREJURY_READ_TOKEN` | Separate token for evidence readers |

Create the API Secret using that file. Prepare a second file with `AWS_ACCESS_KEY_ID`,
`AWS_SECRET_ACCESS_KEY` and, for temporary credentials, `AWS_SESSION_TOKEN`. Restrict the account to
reading the specific backup object keys, and rotate its credentials through your normal Secret management workflow.

```sh
kubectl -n restorejury-system create secret generic evidence-config --from-env-file=api.env
kubectl -n restorejury-system create secret generic backup-reader --from-env-file=backup.env
```

For encrypted backups, create another Secret containing `tink-keyset.json` and include its name in the chart's
backup Secret allowlist. Store credential files outside source control.

## Install the chart

From the repository root, create a values file for the deployment.

```yaml
api:
  existingSecret: evidence-config
operator:
  backupSecretNames:
    - backup-reader
```

Install the operator, CRDs and evidence API, and wait for the deployment to become ready.

```sh
helm upgrade --install restorejury charts/restorejury \
  --namespace restorejury-system --values values-local.yaml --wait --timeout 5m
kubectl -n restorejury-system get deployments,pods,services
```

For the published version, install the OCI chart from the registry:

```sh
helm upgrade --install restorejury oci://ghcr.io/ahmershahdev/restorejury \
  --version 1.0.2 --namespace restorejury-system --values values-local.yaml --wait --timeout 5m
```

The API service is internal to the cluster. Use a local port-forward to validate the dashboard and API:

```sh
kubectl -n restorejury-system port-forward svc/restorejury-api 8080:8080
```

Open [the dashboard](http://localhost:8080/dashboard) and enter the configured read token. With OIDC configured,
the dashboard offers the identity provider sign-in instead.

![RestoreJury connection screen](images/connect.png)

## HTTPS and OIDC

For public dashboard access, configure a trusted ingress controller and a TLS Secret for your domain. Add the
following to your values file.

```yaml
ingress:
  enabled: true
  className: your-ingress-class
  host: restorejury.ahmershah.dev
  tlsSecret: restorejury-tls
```

Configure DNS for the selected host, and require HTTPS at the ingress. The chart publishes the dashboard,
authentication and read API routes. Ingestion and metrics remain available only through the internal service.
Keep the operator-to-API connection on trusted cluster networking and use encrypted transport where required.

To enable OIDC, configure Spring Security's client registration and provider named `restorejury` in the API
configuration Secret. Set the registration's `client-id`, `client-secret`, `scope=openid`, and
`redirect-uri=https://restorejury.ahmershah.dev/login/oauth2/code/restorejury`. Set the provider's
`issuer-uri` to the identity provider URL. Use the same callback in the provider's application settings.

Set `RESTOREJURY_OIDC_GROUPS_CLAIM` (defaults to `groups`),
`RESTOREJURY_OIDC_VIEWER_GROUP` and `RESTOREJURY_OIDC_OPERATOR_GROUP` to match the signed identity token.
Viewer and operator sessions can read evidence. The operator role can also verify evidence integrity.
Machine tokens remain separate. Keep the default Secure, HttpOnly and SameSite=Lax session cookie settings.

## OLM installation

The [OLM bundle](../bundle/generated) installs the operator in its own namespace. Apply the workspace policy
before installing the bundle, using the same namespace and service account name:

```sh
helm template restorejury charts/restorejury --namespace restorejury-system \
  --set api.enabled=false --show-only templates/workspace-policy.yaml | kubectl apply -f -
```

Install the bundle through your OLM catalog or `operator-sdk run bundle`, and grant the resulting
`restorejury-operator` service account a namespaced Role and RoleBinding with `get` on only the permitted
backup and keyset Secret names. Use the full Helm installation for bundled evidence and dashboard access.

```sh
operator-sdk run bundle ghcr.io/ahmershahdev/restorejury-bundle:1.0.0 \
  --namespace restorejury-system
```

## Upgrade and remove

Update the chart values and use `helm upgrade --install` to deploy changes. Apply updated CRDs from the chart's
`crds/generated` directory when upgrading their schema, since Helm keeps CRDs through releases.
Restart the API and operator deployments after rotating environment-based Secrets.

Before removing a deployment, delete the RestoreTrials and wait for all TrialRuns and their isolated namespaces
to finish finalizer cleanup. Then uninstall the chart with `helm uninstall restorejury -n restorejury-system`.
The external evidence database and Kubernetes CRDs remain available for audit and future installations.
