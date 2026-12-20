# Troubleshoot RestoreJury

Start with the affected trial and its most recent run. Check the phase and reason before inspecting infrastructure.

```sh
kubectl -n restorejury-system get restoretrials,trialruns
kubectl -n restorejury-system describe restoretrial accounts
run_name=$(kubectl -n restorejury-system get restoretrial accounts -o jsonpath='{.status.lastRunName}')
kubectl -n restorejury-system get trialrun "$run_name" -o yaml
```

## Common failures

| Symptom | Check |
| --- | --- |
| No run created | Confirm the namespace, operator readiness, schedule, timezone and leader lease |
| Fetching error | Confirm the endpoint, read-only credentials, allowed Secret names, checksum, staging storage and keyset |
| Restoring error | Confirm the engine image version, available storage, CPU/memory quota and container readiness |
| Failed restore | Inspect backup format, truncation, encryption key and check results |
| Checking error | Confirm the query is read-only, returns a supported value, and completes within five seconds |
| Cleaning for longer than expected | Check for a blocked workspace namespace deletion and verify API ingestion availability |
| No dashboard result | Confirm the run has finished, API health and matching operator/ingestion token |

Inspect operator and API logs without exposing the contents of Secrets:

```sh
kubectl -n restorejury-system logs deployment/restorejury-operator --tail=100
kubectl -n restorejury-system logs deployment/restorejury-api --tail=100
kubectl -n restorejury-system get events --sort-by=.lastTimestamp
```

For a live restore, use the TrialRun UID to find its isolated namespace:

```sh
run_uid=$(kubectl -n restorejury-system get trialrun "$run_name" -o jsonpath='{.metadata.uid}')
kubectl get namespaces -l "restorejury.ahmershah.dev/run-uid=$run_uid"
kubectl -n "restorejury-$run_uid" get pods,pvc,networkpolicy,resourcequota
```

The operator retries cleanup and evidence publication automatically. Give the finalizer time to remove the owned
workspace. If a namespace remains terminating, use its status conditions and the responsible Kubernetes
controller's logs to resolve the blocking resource.

## Evidence API and dashboard

- HTTP 401 indicates a missing or invalid bearer credential or identity session.
- HTTP 403 can indicate a missing OIDC group assignment, insufficient role or an invalid CSRF token.
- HTTP 429 includes `Retry-After`. Wait for that interval and configure appropriate instance limits behind a proxy.
- An unavailable dashboard means evidence could not be retrieved. Check `/actuator/health` through the internal service.
- A failed report export may exceed its 500-run or 8 MiB limit. Narrow the inclusive UTC date range.

The chart's admission policy rejects workspace mutations in unrelated namespaces. Verify the matching
operator service account and run labels if an expected operation is denied.

## Notifications

Confirm the notification destination and configured sender, TLS settings and service reachability.
The dispatcher retries unacknowledged deliveries. Use `X-RestoreJury-Event-Id` to deduplicate webhook retries.
If an operator restart interrupts a run, its durable activity and finalizer continue to record the outcome.
