# AGENTS.md: RestoreJury

Brief for coding agents and contributors. Read it before any work. The README is the public summary and
`docs/roadmap.md` holds the tasks.

## What we are building

Restores your database backups on a schedule, checks the data, and records a pass or fail verdict.

A backup job that ends in "Completed" only proves that a file was written. Teams find out that the dump is truncated,
the key is missing or the data is three weeks old on the day they need it. Restore tests fix that, but they are
manual, so they are skipped, and nobody can show an auditor when the last one passed.

## Design

- API group `restorejury.ahmershah.dev`, version `v1alpha1`
- `RestoreTrial`: backup source, engine and version, schedule, checks, time limit. `TrialRun`: one execution with its
  phase and verdict
- A run moves through explicit phases: `Pending`, `Fetching`, `Restoring`, `Checking`, `Cleaning`, then `Passed`,
  `Failed` or `Error`
- `Failed` means the backup is bad. `Error` means the trial could not finish. Never mix the two
- Each run gets its own namespace, a default-deny NetworkPolicy, resource limits and a finalizer that always cleans up
- Checks run as a read-only database user with a statement timeout
- The operator reads backups with read-only credentials and never writes to the backup location
- Modules: `core` (verdict logic, no Spring or Kubernetes imports), `operator`, `api`, `web`

## Stack

Java 21, Spring Boot 4, Java Operator SDK 5, PostgreSQL, Flyway, React, TypeScript, Vite, Testcontainers, Helm, kind,
GitHub Actions.

Out of scope: taking backups, restoring into production, whole-cluster recovery, databases other than PostgreSQL and
MySQL before v1.0.0.

## How to work

1. Take the first open item in the current milestone in `docs/roadmap.md`. Do not start a later milestone early.
2. Check the current docs and stable versions of every library and Kubernetes API you touch. Do not rely on memory.
3. Create a branch from an up-to-date `main`: `feat/`, `fix/`, `docs/`, `test/`, `ci/` or `chore/` plus a short name.
4. Write the change and its tests, then run `./mvnw verify` and, in `web/`, `npm run lint`, `npm run typecheck` and
   `npm test`.
5. Open a pull request, tick the roadmap item in it, and update the README if behaviour changed.

## Rules

- Every commit reaches `main` through a pull request. Never push to `main`. Squash merge only, linear history, threads
  resolved.
- Keep pull requests small to medium: one roadmap item, at most 400 changed lines. Keep each commit to one coherent
  change of at most 250 lines. Lock files and generated files do not count. CI enforces both limits.
- Split a larger item into several pull requests that each leave `main` working.
- Commit subjects are short and imperative, at most 72 characters, with no full stop. No `Co-Authored-By` lines and no
  tool attribution lines.
- No redundant comments. Comment only a non-obvious reason or constraint, never what the code already says. No
  commented-out code, banner comments or TODO notes; use an issue.
- Every behaviour change ships with tests. A bug fix starts with a test that fails.
- Tests never call a real external service. Use containers, kind or small fixtures.
- Add a dependency only when it saves real work, and say why in the pull request.
- Grant the least permission that works, and explain each new permission in the pull request.
- No secrets, tokens, real customer data or personal notes in the repository.
- Claim only what works. Do not describe a planned feature as finished.
- Do not open issues, pull requests or comments on any upstream project unless the owner asks for that exact action.
