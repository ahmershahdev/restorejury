# RestoreJury

RestoreJury schedules PostgreSQL and MySQL backup restore tests in isolated Kubernetes namespaces,
runs read-only data checks and persists pass/fail/error evidence with recovery measurements.

## Install

Use Kubernetes 1.30 or later, a NetworkPolicy-capable CNI, a default StorageClass and a PostgreSQL
evidence database. See the [installation guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/install.md)
for the database and credential Secret setup.

```sh
helm upgrade --install restorejury oci://ghcr.io/ahmershahdev/restorejury \
  --version 1.0.0 --namespace restorejury-system --create-namespace \
  --set api.existingSecret=evidence-config \
  --set 'operator.backupSecretNames[0]=backup-reader'
```

Configure the API credentials and backup reader Secret in the chosen namespace before installation.
The chart's admission policy and RBAC constrain workspace mutations to isolated run namespaces.
The evidence API and dashboard use a ClusterIP service with optional TLS ingress.

Read the [operations guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/operate.md) and
[troubleshooting guide](https://github.com/ahmershahdev/restorejury/blob/main/docs/troubleshoot.md).
