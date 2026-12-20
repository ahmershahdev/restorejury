# Try RestoreJury on kind

Use a Linux shell with Docker, kind 0.33.0, kubectl, Helm 4.3.3, Python 3, OpenSSL and curl installed.
The demo uses the published operator and API images for the local Helm chart, so building the application
is optional.

```sh
bash scripts/kind-demo.sh
```

This creates a dedicated `restorejury-demo` cluster and a separate kubeconfig in the repository root.
It provisions a disposable PostgreSQL evidence store, a local HTTP backup fixture and two RestoreTrials.
The good backup creates an accounts table and one row. The broken backup contains a truncated INSERT.
Both files have matching stored SHA-256 checksums. RestoreJury restores the good backup and checks the row count,
rejects the broken backup, cleans both run namespaces and persists the verdicts.

```sh
export KUBECONFIG="$PWD/kubeconfig-restorejury-demo"
kubectl -n restorejury-system get restoretrials,trialruns
kubectl -n restorejury-system port-forward svc/restorejury-api 8080:8080
```

Open [the dashboard](http://localhost:8080/dashboard). The read token is generated locally and stored in a
Kubernetes Secret. Run the following command in another terminal and paste its output into the dashboard.

```sh
kubectl --kubeconfig kubeconfig-restorejury-demo -n restorejury-system get secret evidence-config \
  -o jsonpath='{.data.RESTOREJURY_READ_TOKEN}' | base64 -d
```

The dashboard shows `good-backup` as Passed and `broken-backup` as Failed. Select a run to see the phase
durations, check results and activity. The backup fixture uses synthetic data and credentials.

When you finish exploring, stop the port-forward and remove the demo cluster.

```sh
kind delete cluster --name restorejury-demo
```
