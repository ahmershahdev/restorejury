# RestoreJury roadmap

GitHub milestones use the same names and dates. A milestone is done when every item is ticked, CI is green on `main`
and the README describes what now works. Each item is one pull request, or several if it would pass the size limit.

## M1 MVP: one PostgreSQL trial

Target: 2027-01-17. Restore a `pg_dump` file from S3-compatible storage on kind and report a verdict in the resource
status.

- [x] Maven multi-module skeleton with the wrapper, formatting, unit tests and CI
- [x] `RestoreTrial` and `TrialRun` resources with schema validation
- [x] Fetch a dump from S3-compatible storage and verify its checksum
- [x] Restore into a throwaway namespace with a default-deny NetworkPolicy
- [x] Run SQL checks and write the verdict and reason to the status
- [x] Clean up after success, failure and an operator restart, with a test for each

## M2 MySQL, schedules and measurements

Target: 2027-01-31. Trials run by themselves and report numbers.

- [x] MySQL trials from `mysqldump` files behind the same engine interface
- [x] Cron schedules with a time zone, a concurrency rule and a time limit
- [x] Recovery time per phase and data age from a user-supplied query
- [x] Compressed and encrypted dumps, with keys read from Secrets
- [x] Failure tests: truncated file, wrong key, wrong engine version, full disk

## M3 Evidence store and API

Target: 2027-02-14. Results outlive the cluster resources.

- [x] PostgreSQL store with Flyway migrations
- [x] REST API for trials, runs and verdicts with keyset pagination and an OpenAPI document
- [x] Hash chain over verdicts with a verify command and a tamper test
- [ ] Prometheus metrics and alert rules for failed and overdue trials
- [ ] Evidence report per database and date range, as JSON and printable HTML

## M4 Dashboard and notifications

Target: 2027-02-28. See at a glance which databases are recoverable.

- [ ] Overview: last verdict, data age and recovery time for each database
- [ ] Run page with phases, check results and logs
- [ ] OIDC sign-in with viewer and operator roles
- [ ] Webhook and email notifications on a changed verdict
- [ ] Keyboard, screen reader and contrast checks in the browser tests

## M5 Packaging and v1.0.0

Target: 2027-03-14. Someone else can install it from Artifact Hub.

- [ ] Helm chart with a values schema and least-privilege RBAC
- [ ] OLM bundle that passes the operator scorecard
- [ ] Signed multi-arch images with an SBOM
- [ ] kind demo with one good and one broken backup
- [ ] Install, operate and troubleshoot guides with screenshots
- [ ] Artifact Hub listings and the v1.0.0 release
