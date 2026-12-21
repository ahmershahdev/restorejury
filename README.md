<p align="center">
  <img src="web/public/favicon.svg" alt="RestoreJury logo" width="96">
</p>

<h1 align="center">RestoreJury</h1>

<p align="center"><strong>Automated database backup restore testing on Kubernetes</strong></p>

<p align="center">
  <img src="https://github.com/ahmershahdev/restorejury/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI">
  <img src="https://img.shields.io/github/v/release/ahmershahdev/restorejury?label=release" alt="Latest release">
</p>

<p align="center">
  <a href="https://restorejury.ahmershah.dev/">Dashboard</a> ·
  <a href="https://github.com/ahmershahdev/restorejury/wiki">Documentation</a> ·
  <a href="docs/demo.md">Quick start</a> ·
  <a href="https://artifacthub.io/packages/helm/restorejury/restorejury">Artifact Hub (Helm)</a> ·
  <a href="https://artifacthub.io/packages/olm/restorejury-operator/restorejury">Artifact Hub (OLM)</a> ·
  <a href="https://ahmershah.dev/projects/restorejury">Project portfolio</a>
</p>

RestoreJury automatically restores PostgreSQL and MySQL database backups on a schedule, checks the recovered data,
and records verifiable recovery evidence.

![Recovery overview showing PostgreSQL and MySQL trial verdicts](docs/images/recovery-overview.png)

## Why RestoreJury?

A completed backup job confirms that a file was written. Missing encryption keys, truncated dumps and stale data
may only become apparent during recovery. RestoreJury makes recovery testing repeatable and auditable.

| Capability | What RestoreJury does |
| --- | --- |
| Scheduled trials | Runs recurring restores with cron, time zones, overlap policies and execution deadlines |
| Verified backups | Streams S3-compatible objects with SHA-256 verification, Gzip and optional authenticated encryption |
| Isolated restores | Creates a separate namespace per run with restricted Pod Security, default-deny networking and quotas |
| Data validation | Executes custom read-only SQL checks with a five-second statement timeout |
| Recovery measurements | Records phase durations, final verdict, activity and optional data age |
| Durable evidence | Saves immutable verdicts in PostgreSQL with a verifiable SHA-256 hash chain |
| Recovery dashboard | Shows database health, run history, check results and JSON or printable HTML reports |
| Access and notifications | Supports OIDC viewer/operator roles, separate API tokens, signed webhooks and SMTP notifications |

## Screenshots

The images show synthetic database evidence in the running packaged application.

| Connection screen | Restore run details |
| --- | --- |
| [![Connect to the evidence API](docs/images/connect.png)](docs/images/connect.png) | [![Run timings and checks](docs/images/run-evidence.png)](docs/images/run-evidence.png) |
| Authenticate with a read token or configured OIDC sign-in. | Inspect recovery time, data age, check results, activity and export reports. |

## Architecture

```mermaid
flowchart TB
    Trial[RestoreTrial and TrialRun] <-->|Watch and reconcile| Operator[Java Kubernetes operator]
    Backup[(S3-compatible backups)] -->|Read only| Operator
    subgraph Workspace[Isolated run namespace]
        Stage[Verified backup volume] --> DB[(PostgreSQL or MySQL)]
        DB --> Checks[Read-only SQL checks]
    end
    Operator --> Stage
    Operator -->|Restore and check| DB
    Operator -->|Publish evidence| API[Spring Boot evidence API]
    API <-->|JDBC and Flyway| Store[(PostgreSQL evidence store)]
    Browser[React dashboard] <-->|HTTPS and authenticated API| API
    OIDC[OIDC provider] <-->|Identity| API
    API -->|Changed verdict| Notify[Webhook and SMTP]
    Prometheus -->|Metrics scrape| API
```

See the [architecture reference](https://github.com/ahmershahdev/restorejury/wiki/Architecture) for trust boundaries.

### Trial lifecycle

```mermaid
flowchart LR
    Pending --> Fetching --> Restoring --> Checking --> Cleaning
    Fetching -->|Failure or error| Cleaning
    Restoring -->|Failure or error| Cleaning
    Cleaning --> Passed
    Cleaning --> Failed
    Cleaning --> Error
    Cleaning -->|Retry| Cleaning
```

| Verdict | Meaning |
| --- | --- |
| Passed | The backup restored and all configured checks passed |
| Failed | Backup content or a configured data check failed |
| Error | The trial could not complete due to an infrastructure, configuration or execution problem |

### Evidence database ERD

```mermaid
erDiagram
    RUN_EVIDENCE ||--o{ NOTIFICATION_OUTBOX : "run_id"
    RUN_EVIDENCE {
        uuid run_id PK
        varchar trial_uid
        varchar verdict
        jsonb payload
        bigint chain_index UK
        text evidence_hash
    }
    NOTIFICATION_OUTBOX {
        uuid run_id PK, FK
        varchar channel PK
        timestamptz delivered_at
    }
    EVIDENCE_CHAIN_HEAD {
        boolean singleton PK
        bigint last_index
        text last_hash
    }
```

See the [evidence model](https://github.com/ahmershahdev/restorejury/wiki/Evidence-model) for the full schema and hash chain.

## Quick start

### Try the kind demo

Requirements are Docker, kind, kubectl, Helm, Python 3, OpenSSL and curl in a Linux shell.

```sh
git clone https://github.com/ahmershahdev/restorejury.git
cd restorejury
bash scripts/kind-demo.sh
```

Follow the [demo guide](docs/demo.md) to access the dashboard and dismantle the disposable cluster.

### Install on Kubernetes

Use Kubernetes 1.30 or later, a NetworkPolicy-capable CNI, a default StorageClass and a PostgreSQL evidence database.
Create the `evidence-config` and `backup-reader` Secrets first using the [installation guide](docs/install.md).

```sh
helm upgrade --install restorejury oci://ghcr.io/ahmershahdev/restorejury \
  --version 1.0.3 --namespace restorejury-system --create-namespace \
  --set api.existingSecret=evidence-config \
  --set 'operator.backupSecretNames[0]=backup-reader'
```

### Define a restore trial

Save this example as `trial.yaml`, substituting your backup location, actual 64-character SHA-256 digest and Secret.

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
  timeLimitSeconds: 600
  checks:
    - name: accounts_present
      query: SELECT CASE WHEN count(*) > 0 THEN 1 ELSE 0 END FROM accounts
      expected: '1'
```

```sh
kubectl apply -f trial.yaml
kubectl -n restorejury-system get restoretrials,trialruns
kubectl -n restorejury-system port-forward svc/restorejury-api 8080:8080
```

Open [http://localhost:8080/dashboard](http://localhost:8080/dashboard) and use the configured read token.
For MySQL, use `engine: MySQL`, the relevant engine version and a mysqldump SQL file.

## Technology stack

| Layer | Technologies |
| --- | --- |
| Core | Java 21, Maven |
| Operator | Java Operator SDK 5, Fabric8 Kubernetes client, AWS SDK, Tink |
| Evidence API | Spring Boot 4, Spring Security, PostgreSQL, Flyway, Prometheus |
| Web | React, TypeScript, Vite |
| Testing | JUnit, Mockito, Testcontainers, Vitest, Playwright, axe, kind, JaCoCo |
| Delivery | Helm, OLM, GHCR, GitHub Actions, Sigstore, SPDX SBOMs |

## Development and quality

Use Java 21, Node.js 24 LTS and Docker for Testcontainers. Build the dashboard before verifying the Java modules.

```sh
cd web
npm ci --ignore-scripts
npm run build
npm run lint
npm run typecheck
npm run test:coverage
cd ..
./mvnw clean verify
```

The core, API and operator enforce 100% instruction, line and branch coverage in CI, with the operator gate enabled during
real kind tests. Web CI enforces 100% line, branch, statement and function coverage. Find the reports in the
[CI workflow artifacts](https://github.com/ahmershahdev/restorejury/actions/workflows/ci.yml). See
[development and testing](https://github.com/ahmershahdev/restorejury/wiki/Development-and-testing) for browser and
production workload tests.

## Status

[RestoreJury v1.0.0](https://github.com/ahmershahdev/restorejury/releases/tag/v1.0.0) is published with signed AMD64
and ARM64 images, SPDX SBOMs, an OCI Helm chart and an OLM bundle. The repositories are registered on Artifact Hub.
The [Helm chart](https://artifacthub.io/packages/helm/restorejury/restorejury) and
[OLM operator](https://artifacthub.io/packages/olm/restorejury-operator/restorejury) package pages are indexed periodically.
See the [roadmap](docs/roadmap.md) and [release verification](docs/release.md).

## Documentation

| Guide | What you will find |
| --- | --- |
| [GitHub wiki](https://github.com/ahmershahdev/restorejury/wiki) | Complete technical and operational documentation |
| [Operate](docs/operate.md) · [Troubleshoot](docs/troubleshoot.md) | Trial definitions, reports and diagnosis |
| [OpenAPI](api/src/main/resources/openapi.yaml) | REST API endpoint and schema reference |
| [Project page](https://ahmershah.dev/projects/restorejury) | Screenshots, engineering details and package links |
| [Narrated walkthrough](https://ahmershah.dev/projects/restorejury/walkthrough-720.mp4) | Recovery dashboard and synthetic evidence (1:34) |
| [Case study](https://ahmershah.dev/blogs/restorejury-case-study-database-restore-verification) | Architecture, failure testing, evidence and lessons learned |
| [Engineering article](https://ahmershah.dev/blogs/a-backup-is-only-as-good-as-its-restore) | What restore tests prove and where backup verification breaks |

The portfolio pages are deployed independently of the RestoreJury repository.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report security problems as described in [SECURITY.md](SECURITY.md).

## License

[Apache-2.0](LICENSE).
