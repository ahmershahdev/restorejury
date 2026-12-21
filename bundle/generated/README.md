# RestoreJury operator

![RestoreJury OLM operator logo](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-olm-logo.svg)

RestoreJury schedules PostgreSQL and MySQL backup restore tests in isolated Kubernetes namespaces, checks the
recovered data and records verdicts and recovery measurements.

## Screenshots

| Connect to the evidence API | Recovery overview |
| :---: | :---: |
| [![Connection screen](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-connect.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/connect.png) | [![Recovery overview](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-overview.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/recovery-overview.png) |
| **Restore verdict and timings** | **Check results and evidence reports** |
| [![Restore verdict and timings](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-run.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/run-evidence.png) | [![Check results and evidence reports](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/readme-report.png)](https://raw.githubusercontent.com/ahmershahdev/restorejury/main/docs/images/run-evidence.png) |

Select a screenshot to view the full-size image.

## Operator capabilities

- Schedule restore tests from read-only S3-compatible backup storage.
- Verify checksums, restore into disposable restricted workspaces and run read-only SQL checks.
- Report phase, verdict and recovery measurements in Kubernetes custom resource status.
- Clean up workspaces automatically after each run.

## Install using OLM

Use Kubernetes 1.30+, a NetworkPolicy-capable CNI, a default StorageClass, OLM and Operator SDK.
Prepare a read-only backup credential file as described in the
[installation guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/install.md#prepare-credentials).
Create the namespace, apply the workspace admission policy and install the signed bundle.

```sh
kubectl create namespace restorejury-system
kubectl label namespace restorejury-system pod-security.kubernetes.io/enforce=restricted
kubectl -n restorejury-system create secret generic backup-reader --from-env-file=backup.env
helm template restorejury oci://ghcr.io/ahmershahdev/restorejury --version 1.0.0 \
  --namespace restorejury-system --set api.enabled=false \
  --show-only templates/workspace-policy.yaml | kubectl apply -f -
operator-sdk run bundle ghcr.io/ahmershahdev/restorejury-bundle:1.0.0 \
  --namespace restorejury-system
kubectl -n restorejury-system create role restorejury-backup-reader \
  --verb=get --resource=secrets --resource-name=backup-reader
kubectl -n restorejury-system create rolebinding restorejury-backup-reader \
  --role=restorejury-backup-reader --serviceaccount=restorejury-system:restorejury-operator
```

The OLM bundle installs the operator and CRDs. Use the
[Helm chart](https://artifacthub.io/packages/helm/restorejury/restorejury) for the evidence API and dashboard.

## Verify the bundle

```sh
cosign verify ghcr.io/ahmershahdev/restorejury-bundle:1.0.0 \
  --certificate-identity https://github.com/ahmershahdev/restorejury/.github/workflows/publish.yml@refs/tags/v1.0.0 \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

## Resources

| Resource | Purpose |
| --- | --- |
| `RestoreTrial` | Backup source, database engine, schedule, time limit and validation checks |
| `TrialRun` | Isolated execution, phase, verdict and evidence |

Follow the [operations guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/operate.md) to create trials.
See [troubleshooting](https://github.com/ahmershahdev/restorejury/blob/main/docs/troubleshoot.md) and
[release verification](https://github.com/ahmershahdev/restorejury/blob/main/docs/release.md).

Licensed under [Apache-2.0](https://github.com/ahmershahdev/restorejury/blob/main/LICENSE).
