# Operate RestoreJury

## Define a trial

Apply this example in the installed operator namespace after adjusting the source object and its real SHA-256.
The credential Secret must be in the chart's backup Secret allowlist.

```yaml
apiVersion: restorejury.ahmershah.dev/v1alpha1
kind: RestoreTrial
metadata:
  name: accounts
  namespace: restorejury-system
spec:
  source:
    bucket: database-backups
    key: accounts.dump
    sha256: REPLACE_WITH_THE_64_CHARACTER_SHA256
    region: us-east-1
    credentialSecret: backup-reader
  engine: PostgreSQL
  engineVersion: '18'
  schedule: '0 2 * * *'
  timeZone: UTC
  concurrencyPolicy: Forbid
  timeLimitSeconds: 600
  checks:
    - name: accounts_present
      query: SELECT CASE WHEN count(*) > 0 THEN 1 ELSE 0 END FROM accounts
      expected: '1'
```

```sh
kubectl apply -f trial.yaml
kubectl -n restorejury-system get restoretrials,trialruns
```

For S3-compatible storage, supply `source.endpoint`. For MySQL, use `engine: MySQL`, an appropriate
`engineVersion` and a mysqldump SQL file. Omit `schedule` for a single restore per resource generation.
Use `Allow` for overlapping runs when the cluster has sufficient resources.

Set `source.compression: Gzip` for compressed objects and `source.encryptionSecret` for a Tink streaming
AEAD keyset. Compress before encrypting when using both. The source checksum covers the stored object bytes.

Each restore uses a fresh namespace with default-deny networking, a resource quota, a limited staging volume
and a restricted database pod. Checks run with read-only privileges and a five-second statement timeout.
Use `dataAgeQuery` to return a single integer Unix timestamp in seconds if freshness needs measurement.

## Read the dashboard and evidence

The recovery overview displays the latest outcome, age and recovery duration by database. Filter by verdict,
search by database or namespace, and select a row to inspect a run.

![Recovery overview with sample restore verdicts](images/recovery-overview.png)

A run shows its final verdict, phase timings, check results and activity history. Generate a JSON report or a
printable HTML report for a database and inclusive UTC date range from its run page.

![Restore run with activity and checks](images/run-evidence.png)

Screenshots use synthetic database evidence in a running packaged API.

| Verdict | Meaning |
| --- | --- |
| Passed | The backup restored and every check passed |
| Failed | The backup content or a configured check failed |
| Error | The trial could not complete due to an infrastructure or configuration problem |

## Monitor and notify

Set up Prometheus to scrape the API's internal `/actuator/prometheus` endpoint with the read token. Load
[the alert rules](../monitoring/restorejury.rules.yml) and use the scrape job name `restorejury`. Alerts monitor
failures, errors, overdue scheduled trials and metrics refresh health.

To receive changed-verdict notifications, configure the API environment with an HTTPS
`RESTOREJURY_NOTIFY_WEBHOOK` and `RESTOREJURY_NOTIFY_WEBHOOK_SECRET` of at least 32 bytes, or set
`RESTOREJURY_NOTIFY_EMAIL` and `RESTOREJURY_NOTIFY_EMAIL_FROM` with the SMTP settings. The webhook includes
a stable event ID and HMAC-SHA256 signature. The durable queue retries deliveries with exponential backoff.

## Verify or export stored evidence

The operator role can run integrity verification in the browser. To independently check the chain, use the API
JAR in a secure environment configured with the evidence database credentials:

```sh
java -jar api/target/api-0.1.0-SNAPSHOT.jar verify
```

Record the reported count and chain head outside the evidence store. An invalid chain returns a nonzero status.
Reports cover at most 500 runs or 8 MiB of evidence per request. Reduce the date range to export larger histories.
