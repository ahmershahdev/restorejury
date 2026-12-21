# RestoreJury

![RestoreJury Helm chart logo](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-helm-logo.svg)

Automated PostgreSQL and MySQL backup restore testing on Kubernetes. RestoreJury checks recovered data in
disposable namespaces and records recovery verdicts, timings and data age as durable audit evidence.

## Screenshots

| Connect to the evidence API | Recovery overview |
| :---: | :---: |
| [![Connection screen](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-connect.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/connect.png) | [![Recovery overview](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-overview.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/recovery-overview.png) |
| **Restore verdict and timings** | **Check results and evidence reports** |
| [![Restore verdict and timings](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-run.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/run-evidence.png) | [![Check results and evidence reports](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-report.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/run-evidence.png) |

Select a screenshot to view the full-size image.

## Features

- Scheduled restore trials from S3-compatible storage with checksum and optional encryption verification.
- Isolated workspaces with restricted Pod Security, network policies, quotas and automatic cleanup.
- Read-only SQL checks, recovery time and data age measurements, and distinct Passed, Failed and Error verdicts.
- PostgreSQL evidence store with a hash chain, dashboard, API, reports and notifications.

## Prerequisites

- Kubernetes 1.30+ with a NetworkPolicy-capable CNI and a default StorageClass.
- Helm 4.3.3 or compatible and permission to install CRDs, RBAC and admission policies.
- A reachable PostgreSQL evidence database and a read-only S3-compatible backup account.

## Installation

Create the namespace and configure the credentials in the
[installation guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/install.md).
Prepare `api.env` with the JDBC connection and distinct ingest and read tokens, and `backup.env` with
read-only object storage credentials. Keep the files outside source control.

```sh
kubectl create namespace restorejury-system
kubectl label namespace restorejury-system pod-security.kubernetes.io/enforce=restricted
kubectl -n restorejury-system create secret generic evidence-config --from-env-file=api.env
kubectl -n restorejury-system create secret generic backup-reader --from-env-file=backup.env
helm upgrade --install restorejury oci://ghcr.io/ahmershahdev/restorejury \
  --version 1.0.4 --namespace restorejury-system \
  --set api.existingSecret=evidence-config \
  --set 'operator.backupSecretNames[0]=backup-reader' --wait --timeout 5m
kubectl -n restorejury-system get deployments,pods,services
```

Open the evidence dashboard at <http://localhost:8080/dashboard> using a local port-forward.

```sh
kubectl -n restorejury-system port-forward svc/restorejury-api 8080:8080
```

Authenticate using a read token or configured OIDC provider. Follow the
[operations guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/operate.md) to create a `RestoreTrial`.

## Configuration

| Value | Default | Purpose |
| --- | --- | --- |
| `api.enabled` | `true` | Deploy evidence API and dashboard |
| `api.existingSecret` | `""` | Evidence database and token Secret |
| `operator.backupSecretNames` | `[]` | Allowed backup credential and encryption Secrets |
| `operator.replicas` | `1` | Operator replicas |
| `operator.stagingSize` | `5Gi` | Temporary staging storage limit |
| `operator.evidenceEndpoint` | `""` | External evidence API endpoint |
| `operator.evidenceSecret` | `""` | External evidence ingest token Secret |
| `ingress.enabled` | `false` | Enable HTTPS ingress |

The chart includes a JSON values schema and the `RestoreTrial` and `TrialRun` CRDs.

## Verify the signature

```sh
cosign verify ghcr.io/ahmershahdev/restorejury:1.0.4 \
  --certificate-identity https://github.com/ahmershahdev/restorejury/.github/workflows/publish-helm.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

The default runtime images are pinned by digest. See the
[release guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/release.md) for image signatures and SBOMs.

## Upgrade and uninstall

Use `helm upgrade --install` with your saved values. Apply changed CRDs explicitly before upgrading their
schemas. Delete RestoreTrials and wait for TrialRun finalizer cleanup before uninstalling.

```sh
helm uninstall restorejury --namespace restorejury-system
```

The external evidence database and CRDs are retained.

## Documentation

- [Local kind demo](https://github.com/ahmershahdev/restorejury/blob/main/docs/demo.md)
- [Troubleshooting](https://github.com/ahmershahdev/restorejury/blob/main/docs/troubleshoot.md)
- [Source and support](https://github.com/ahmershahdev/restorejury)

Licensed under [Apache-2.0](https://github.com/ahmershahdev/restorejury/blob/main/LICENSE).
