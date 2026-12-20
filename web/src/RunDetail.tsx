import { useEffect, useState, type MouseEvent } from 'react'
import { duration, fetchEvidence, utcDate, type RunEvidence, type Verdict } from './evidence'
import { EvidenceReportForm } from './EvidenceReportForm'

export type Navigate = (event: MouseEvent<HTMLAnchorElement>, path: string) => void
const phases = ['Pending', 'Fetching', 'Restoring', 'Checking', 'Cleaning'] as const

function VerdictBadge({ verdict }: { verdict: Verdict }) {
  return <span className={`verdict ${verdict.toLowerCase()}`}><span className="dot" />{verdict}</span>
}

export function RunDetail({ id, token, navigate }: { id: string; token: string | null; navigate: Navigate }) {
  const [run, setRun] = useState<RunEvidence | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    fetchEvidence<RunEvidence>(`runs/${encodeURIComponent(id)}`, token, controller.signal).then(value => {
      if (!controller.signal.aborted) setRun(value)
    }).catch((failure: unknown) => {
      if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : 'Unable to load this run.')
    })
    return () => controller.abort()
  }, [id, token, revision])

  return <main id="main" tabIndex={-1} aria-labelledby="run-title" className="overview run-detail">
    <nav className="eyebrow breadcrumb" aria-label="Breadcrumb">
      <a href="/">Home</a><span aria-hidden="true"> / </span>
      <a href="/dashboard" onClick={event => navigate(event, '/dashboard')}>Overview</a>
      <span aria-hidden="true"> / </span><span aria-current="page">Run evidence</span>
    </nav>
    {!run ? <section className="detail-panel">
      <h1 id="run-title">Run evidence<span>.</span></h1>
      {error ? <><p role="alert">{error}</p><button className="secondary" onClick={() => { setError(null); setRevision(value => value + 1) }}>Retry</button></> : <p role="status">Loading run evidence…</p>}
    </section> : <><RunContent run={run} /><EvidenceReportForm run={run} token={token} /></>}
  </main>
}

export function RunContent({ run }: { run: RunEvidence }) {
  const measurements = run.phaseDurationsMillis
  const recovery = measurements.Restoring === undefined ? null :
    ((measurements.Fetching ?? 0) + measurements.Restoring + (measurements.Checking ?? 0)) / 1000
  return <>
    <div className="page-heading detail-heading">
      <div><h1 id="run-title">{run.trial.name}<span>.</span></h1><p>{run.trial.namespace} · {run.trial.engine} {run.trial.engineVersion}</p></div>
      <VerdictBadge verdict={run.verdict} />
    </div>
    <p className="run-reason">{run.reason}</p>
    <section className="stats" aria-label="Run measurements">
      <div className="stat"><p>Recovery time</p><strong>{duration(recovery)}</strong></div>
      <div className="stat"><p>Data age</p><strong>{duration(run.dataAge?.seconds ?? null)}</strong></div>
      <div className="stat"><p>Checks recorded</p><strong>{run.checks.length}</strong></div>
    </section>
    <div className="detail-grid">
      <section className="detail-panel" aria-labelledby="phases-heading">
        <h2 id="phases-heading">Phase timings</h2>
        <ol className="phase-list">{phases.map(phase => <li key={phase}>
          <span className={measurements[phase] === undefined ? 'phase-dot unrecorded' : 'phase-dot'} />
          <strong>{phase}</strong><span>{measurements[phase] === undefined ? 'Unavailable' : duration(measurements[phase] / 1000)}</span>
        </li>)}</ol>
      </section>
      <section className="detail-panel" aria-labelledby="run-heading">
        <h2 id="run-heading">Run information</h2>
        <dl className="run-meta">
          <dt>Run name</dt><dd>{run.runName}</dd>
          <dt>Run ID</dt><dd className="monospace">{run.id}</dd>
          <dt>Started (UTC)</dt><dd>{run.startedAt ? utcDate.format(new Date(run.startedAt)) : 'Unavailable'}</dd>
          <dt>Finished (UTC)</dt><dd>{utcDate.format(new Date(run.finishedAt))}</dd>
          <dt>Newest data (UTC)</dt><dd>{run.dataAge ? utcDate.format(new Date(run.dataAge.newestDataAt)) : 'Unavailable'}</dd>
        </dl>
      </section>
    </div>
    <section className="detail-panel check-panel" aria-labelledby="checks-heading">
      <h2 id="checks-heading">Check results</h2>
      {run.checks.length === 0 ? <p>No checks were recorded for this run.</p> : <ul className="check-list">
        {run.checks.map((check, index) => <li key={`${index}-${check.name}`}>
          <div><strong>{check.name}</strong><p>{check.reason}</p></div>
          <VerdictBadge verdict={check.phase} /><span>{duration(check.durationMillis / 1000)}</span>
        </li>)}
      </ul>}
    </section>
    <section className="detail-panel activity-panel" aria-labelledby="activity-heading">
      <h2 id="activity-heading">Activity log</h2>
      {!run.events?.length ? <p>Timestamped activity is unavailable for this run.</p> : <ol className="activity-log">
        {run.events.map((event, index) => <li key={`${event.occurredAt}-${index}`}>
          <time dateTime={event.occurredAt}>{event.occurredAt}</time><strong>{event.phase}</strong><span>{event.message}</span>
        </li>)}
      </ol>}
    </section>
  </>
}
