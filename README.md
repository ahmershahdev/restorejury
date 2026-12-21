# RestoreJury

RestoreJury automatically restores PostgreSQL and MySQL database backups on a schedule, checks the recovered data,
and records verifiable recovery evidence.

## Why RestoreJury?

A completed backup job confirms that a file was written. Missing encryption keys, truncated dumps and stale data
may only become apparent during recovery. RestoreJury makes recovery testing repeatable and auditable.

- Schedule restore trials with cron, time zones, concurrency policies and execution deadlines.
- Fetch and verify S3-compatible backups, with optional Gzip and authenticated encryption.
- Restore each backup in an isolated Kubernetes namespace with restricted networking and resource limits.
- Run custom read-only SQL checks and measure phase durations and data age.
- Record immutable evidence in PostgreSQL, verify its SHA-256 hash chain and export date-range reports.
- Inspect verdicts and activity in a dashboard with OIDC roles, or receive signed webhook and email notifications.

## Status

[RestoreJury v1.0.0](https://github.com/ahmershahdev/restorejury/releases/tag/v1.0.0) is published with signed AMD64
and ARM64 images, SPDX SBOMs, an OCI Helm chart and an OLM bundle. Artifact Hub registration remains outstanding.
See the [roadmap](docs/roadmap.md) and [release verification](docs/release.md).

## Documentation

| Guide | What you will find |
| --- | --- |
| [GitHub wiki](https://github.com/ahmershahdev/restorejury/wiki) | Complete technical and operational documentation |
| [Kind demo](docs/demo.md) | Try a good and a broken backup on a disposable cluster |
| [Install](docs/install.md) | Helm, OLM, evidence database, credentials, ingress and OIDC |
| [Operate](docs/operate.md) | Trial definitions, reports, monitoring and notifications |
| [Troubleshoot](docs/troubleshoot.md) | Diagnose failures, cleanup and access problems |
| [OpenAPI](api/src/main/resources/openapi.yaml) | REST API endpoint and schema reference |

## Out of scope

Taking backups, restoring into production, whole-cluster recovery, and engines other than PostgreSQL and MySQL.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report security problems as described in [SECURITY.md](SECURITY.md).

## License

[Apache-2.0](LICENSE).
