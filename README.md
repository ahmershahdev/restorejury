# RestoreJury

Restores your database backups on a schedule, checks the data, and records a pass or fail verdict.

## The problem

A backup job that ends in "Completed" only proves that a file was written. Teams find out that the dump is truncated,
the key is missing or the data is three weeks old on the day they need it. Restore tests fix that, but they are
manual, so they are skipped, and nobody can show an auditor when the last one passed.

## What makes it different

- Tests the database, not only the volume: each trial runs your own SQL checks on the restored data
- Schedules recurring restore tests with explicit time zones and overlap policies
- Measures per-phase recovery time and the age of restored data
- Every trial runs in a throwaway namespace with no network path to production
- Stores verdicts in a SHA-256 hash chain to detect changed or missing evidence
- One resource for PostgreSQL and MySQL, whichever tool wrote the dump

## Status

RestoreJury [v1.0.0](https://github.com/ahmershahdev/restorejury/releases/tag/v1.0.0) is published.
The release includes signed container images for Linux AMD64 and ARM64, the OCI Helm chart, the operator bundle
and archive checksums. See [release verification](docs/release.md) for the registry references and signature identity.

PostgreSQL and MySQL trials are implemented and exercised on kind. The backup fetcher streams S3-compatible objects and
publishes the local file only after SHA-256
verification. The tasks for each milestone are in [docs/roadmap.md](docs/roadmap.md).

The workspace manager provisions a namespace for each run with restricted Pod Security, a default-deny network
policy, resource quotas and bounded backup storage.

CI exercises isolated PostgreSQL restores with plain SQL and pg_dump archives, and MySQL restores with SQL dumps on kind.
SQL checks use a dedicated read-only database role with a five-second statement timeout.
The run reconciler advances phases and records the verdict, reason and check results before cleanup.
The cleanup finalizer removes run workspaces and abandoned staging files, retrying until deletion completes.
Trials can use a five-field cron schedule with an IANA time zone (UTC by default). `Forbid` skips overlapping runs,
while `Allow` permits separate isolated runs. Missed ticks coalesce into one execution after a restart. A trial without
a schedule runs once per resource generation. `timeLimitSeconds` bounds the execution and cleanup remains retryable.
Each completed phase records its elapsed milliseconds. Set `dataAgeQuery` to a read-only query returning a single
integer Unix timestamp in seconds, such as `SELECT EXTRACT(EPOCH FROM MAX(updated_at))::bigint FROM accounts`
in PostgreSQL or `SELECT UNIX_TIMESTAMP(MAX(updated_at)) FROM accounts` in MySQL with whole-second timestamps.
The status records the newest data timestamp and its age at check time. Invalid or future timestamps produce `Error`.
For compressed objects, set `source.compression` to `Gzip`. For authenticated encryption, set
`source.encryptionSecret` to a Secret in the trial's namespace containing the JSON Tink streaming AEAD keyset under
`tink-keyset.json`. Encrypt using Tink AES256_GCM_HKDF_1MB with empty associated data and compress before encrypting
when both are enabled. The SHA-256 in `source.sha256` always covers the stored object as fetched. Decoded backups are
bounded to 2 GiB and verified again after staging into the isolated workspace.
CI exercises truncated and wrongly encrypted objects, unavailable engine versions and exhausted database storage.
The verdict distinguishes invalid backup content (`Failed`) from infrastructure failures (`Error`).
The API module includes a PostgreSQL evidence schema managed by Flyway and an immutable, idempotent verdict repository.
Its internal ingestion endpoint accepts authenticated evidence at `POST /internal/v1/evidence`. Configure the API with
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` and a high-entropy
`RESTOREJURY_INGEST_TOKEN` of at least 32 characters.
Configure the operator with `RESTOREJURY_EVIDENCE_ENDPOINT` (the full ingestion URL) and `RESTOREJURY_EVIDENCE_TOKEN`
matching the API token. It persists the completed snapshot before sending and retries publication until acknowledged,
then marks the run terminal. Completed runs can be backfilled when the evidence store is enabled.
Configure a separate `RESTOREJURY_READ_TOKEN` to read the latest recorded database trials, run history and verdicts
through `/api/v1/trials`, `/api/v1/runs` and `/api/v1/verdicts`. Lists use keyset pagination with a maximum of 100 rows.
The [OpenAPI contract](api/src/main/resources/openapi.yaml) is also available at `/api/v1/openapi.yaml`.
Each durable verdict extends the evidence hash chain in the same transaction as its insertion. Run
`java -jar api/target/api-1.0.0.jar verify` with the evidence database configuration to check the chain.
The command prints the record count and head hash for independent audit records, and returns a nonzero exit code if
evidence has changed or records are missing.
Prometheus metrics are exposed at `/actuator/prometheus` using the read token, with a configurable
`RESTOREJURY_METRICS_REFRESH` interval (default `30s`). Load [the alert rules](monitoring/restorejury.rules.yml) and
name the scrape job `restorejury`. Recorded scheduled trials become overdue when the next cron occurrence after
their latest completed run plus its time limit has elapsed.
Download an evidence report at `/api/v1/reports/{uid}?from=2026-12-01&to=2026-12-31&format=json` or use
`format=html` for a printable report. Dates are inclusive in UTC. Reports include the full matching evidence,
verdict totals and global chain verification from a consistent database snapshot. Use a shorter range when the
report exceeds 500 runs or 8 MiB of evidence.
New runs include a bounded activity log with timestamped operator phase transitions and reasons. The log survives
operator restarts and is included in stored evidence and printable reports.
Select a database in the dashboard to inspect its latest run, phase timings, check results and activity log.

For OIDC, configure the Spring Boot client registration named `restorejury` with `openid` scope, the client ID,
client secret, provider issuer URI and the HTTPS callback URL `/login/oauth2/code/restorejury`. Set
`RESTOREJURY_OIDC_GROUPS_CLAIM` (default `groups`), `RESTOREJURY_OIDC_VIEWER_GROUP` (default `restorejury-viewer`)
and `RESTOREJURY_OIDC_OPERATOR_GROUP` (default `restorejury-operator`) to match the signed ID token claims.
Users in the viewer or operator group can read evidence. Operators can also verify the stored hash chain from the
dashboard, using a CSRF-protected request to `/api/v1/integrity/verify`.
The `/session` endpoint supplies the role and CSRF token for an authenticated browser session. Machine clients
continue to use their separate bearer credentials. Session cookies are Secure, HttpOnly and SameSite=Lax by default.

Each API instance applies token-bucket limits before authentication. Configure requests per minute with
`RESTOREJURY_RATE_READ` (600), `RESTOREJURY_RATE_INGEST` (300), `RESTOREJURY_RATE_AUTH` (120) and
`RESTOREJURY_RATE_INTEGRITY` (6). Bursts are bounded independently and throttled requests return HTTP 429 with
`Retry-After`. Integrity verification uses the authenticated OIDC subject when a session exists. Other limits use the
direct connection peer address. For a reverse proxy, size the instance limits for its
traffic and enforce per-client limits at the trusted ingress.

Changed verdicts for the latest completed database trial can be recorded in a transactional notification queue.
The queue preserves per-database ordering and uses expiring delivery leases so retries survive process restarts.
Configure `RESTOREJURY_NOTIFY_WEBHOOK` with an HTTPS destination and `RESTOREJURY_NOTIFY_WEBHOOK_SECRET` with a
high-entropy shared secret (at least 32 bytes). Webhooks contain JSON evidence metadata with
`X-RestoreJury-Event-Id` and an HMAC-SHA256 of the raw body in `X-RestoreJury-Signature` (`sha256=<hex>`).
For email, set `RESTOREJURY_NOTIFY_EMAIL` to the recipient and `RESTOREJURY_NOTIFY_EMAIL_FROM` to the sender, and
configure Spring Boot's SMTP host, port, authentication and credentials. SMTP requires STARTTLS by default.
The dispatcher retries failed deliveries with exponential backoff. Delivery is at-least-once; webhook receivers can
deduplicate using the stable run event ID. `RESTOREJURY_NOTIFY_POLL` controls the queue polling interval (default `5s`).

### Local development

The Helm chart in `charts/restorejury` installs the operator, CRDs and optional evidence API.
The chart and the published release pin the verified image digests.
Set `api.existingSecret` to the API configuration Secret, and list backup and encryption Secrets in
`operator.backupSecretNames`. Override the chart image references to use locally built images.
For HTTPS access, enable `ingress.enabled` and configure `ingress.className`, `ingress.host` and
`ingress.tlsSecret` for your ingress controller. The public routes exclude evidence ingestion and metrics.
The chart's admission policy constrains operator workspace writes and exec requests to restricted run namespaces.
Use a cluster network implementation that enforces NetworkPolicy.

The OLM bundle in `bundle/generated` describes an operator installed in its own namespace. Generate its
workspace admission policy from the chart before granting the bundle's permissions, using
`helm template restorejury charts/restorejury --namespace <namespace> --set api.enabled=false --show-only templates/workspace-policy.yaml`
and apply that manifest to the cluster. Grant its `restorejury-operator` service account read access to the named
backup and encryption Secrets with a namespaced Role and RoleBinding. Use the full Helm installation for
bundled evidence and dashboard access.

The image publishing workflow builds Linux AMD64 and ARM64 images, verifies that both architectures have an
SPDX SBOM, then signs and verifies the image index digest with Sigstore and the GitHub Actions workload identity.
The workflow uses GitHub's short-lived registry credentials and accepts release tags matching the Maven version.
Images are available from GitHub Container Registry as `ghcr.io/ahmershahdev/restorejury-operator` and
`ghcr.io/ahmershahdev/restorejury-api`.

Run [the kind demo](docs/demo.md) to see a good and a broken backup restore, evidence publication and dashboard.

See the [installation](docs/install.md), [operations](docs/operate.md) and [troubleshooting](docs/troubleshoot.md)
guides for deployment and day-to-day use.

Use Java 21 and Node.js 24 LTS. Build the web application with `npm ci --ignore-scripts` and `npm run build` inside
`web/`, then run `./mvnw clean verify` (Windows: `mvnw.cmd clean verify`) from the repository root. The API's
executable JAR includes the production dashboard, served on the same origin at `/`. HTML receives a fresh CSP nonce
per response; content-hashed assets are cached for one year and evidence responses are never stored by HTTP caches.
For the web workspace, run `npm ci --ignore-scripts` inside `web/` followed by `npm run lint`,
`npm run typecheck` and `npm test`.
Java verification generates JaCoCo reports at each module's `target/site/jacoco/index.html`. The core and API
modules require 100% line, branch and instruction coverage. The operator enforces these thresholds when its real
Kubernetes tests run with `RESTOREJURY_KIND_TEST=true`. Run `npm run test:coverage` in `web/` for the web report at
`coverage/index.html`. Web verification requires 100% line, branch, statement and function coverage. CI publishes
the Java and web reports as workflow artifacts.
Run `npm run browser:install -- chromium` and `npm run test:browser` for the keyboard, responsive, accessible-role,
contrast and report-download browser tests. The tests use local fixture responses and axe WCAG 2.1 AA checks.
For the production workload, build the web and API as above, then run
`docker build -f api/Dockerfile -t restorejury-api:ci .` and `bash scripts/test-production.sh` from the repository root.
The script starts isolated PostgreSQL, Keycloak, API and Chromium containers with generated fixture credentials.
Five users exercise role-specific browser workflows, mixed evidence reads and writes, rate limiting, and restart
persistence. CI also runs five restore trials through
the installed Helm chart using real PostgreSQL and MySQL containers and checks all three terminal verdicts.
`npm run dev` starts the local web development server. Set `RESTOREJURY_API_ORIGIN` to the API server's origin
before starting Vite. The dashboard accepts the configured read token in memory, refreshes the latest database
verdicts every minute, and shows recorded data age and recovery time with search and verdict filters.

Apply the resource definitions to a disposable Kubernetes cluster with
`kubectl apply -f operator/src/main/resources/crds/restorejury.yaml`. A `RestoreTrial` describes the backup and SQL
checks. Each `TrialRun` carries an immutable input snapshot and a status subresource that records its phase.

Build the operator with `./mvnw verify` and start it with `java -jar operator/target/operator-1.0.0.jar`.
It watches the `default` namespace by default. Set `--restorejury.namespace=<namespace>` to select another.
The source Secret must contain `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`, with permissions limited to reading
the backup. Temporary credentials can also include `AWS_SESSION_TOKEN`.

| Milestone | Target | Result |
| --- | --- | --- |
| M1 MVP: one PostgreSQL trial | 2027-01-17 | Restore a `pg_dump` file from S3-compatible storage on kind and report a verdict in the resource status. |
| M2 MySQL, schedules and measurements | 2027-01-31 | Trials run by themselves and report numbers. |
| M3 Evidence store and API | 2027-02-14 | Results outlive the cluster resources. |
| M4 Dashboard and notifications | 2027-02-28 | See at a glance which databases are recoverable. |
| M5 Packaging and v1.0.0 | 2027-03-14 | Someone else can install it from Artifact Hub. |

## Stack

Java 21, Spring Boot 4, Java Operator SDK 5, PostgreSQL, Flyway, React, TypeScript, Vite, Testcontainers, Helm, kind,
GitHub Actions.

Planned [Artifact Hub](https://artifacthub.io) listings: Helm chart, OLM operator.

## Out of scope

Taking backups, restoring into production, whole-cluster recovery, databases other than PostgreSQL and MySQL before
v1.0.0.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report security problems as described in [SECURITY.md](SECURITY.md).

## License

[Apache-2.0](LICENSE).
