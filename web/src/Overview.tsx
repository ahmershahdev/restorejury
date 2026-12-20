import { useEffect, useState } from 'react'
import { duration, fetchTrials, utcDate, type TrialSummary, type Verdict } from './evidence'
import type { Navigate } from './RunDetail'
import { type BrowserSession } from './session'
import { IntegrityCheck } from './IntegrityCheck'

type Status = { loading: boolean; error: string | null; updated: Date | null }

export function Overview({ token, navigate, session }: { token: string | null; navigate: Navigate; session: BrowserSession | null }) {
  const [trials, setTrials] = useState<TrialSummary[]>([])
  const [status, setStatus] = useState<Status>({ loading: true, error: null, updated: null })
  const [revision, setRevision] = useState(0)
  const [search, setSearch] = useState('')
  const [verdict, setVerdict] = useState<Verdict | 'All'>('All')

  function refresh() {
    setStatus(previous => ({ ...previous, loading: true, error: null }))
    setRevision(value => value + 1)
  }

  useEffect(() => {
    const controller = new AbortController()
    fetchTrials(token, controller.signal).then(items => {
      if (controller.signal.aborted) return
      setTrials(items)
      setStatus({ loading: false, error: null, updated: new Date() })
    }).catch((error: unknown) => {
      if (controller.signal.aborted) return
      setStatus(previous => ({ ...previous, loading: false, error: error instanceof Error ? error.message : 'Unable to load evidence.' }))
    })
    const timer = window.setTimeout(refresh, 60000)
    return () => { controller.abort(); window.clearTimeout(timer) }
  }, [token, revision])

  const filtered = trials.filter(item => {
    const term = `${item.trial.namespace}/${item.trial.name} ${item.trial.engine}`.toLowerCase()
    return term.includes(search.trim().toLowerCase()) && (verdict === 'All' || item.lastVerdict === verdict)
  })

  return <main id="main" tabIndex={-1} aria-labelledby="overview-title" className="overview">
    <div className="page-heading">
      <div>
        <nav className="eyebrow breadcrumb" aria-label="Breadcrumb">
          <a href="/">Home</a><span aria-hidden="true"> / </span><span aria-current="page">Overview</span>
        </nav>
        <h1 id="overview-title">Recovery overview<span>.</span></h1>
        <p>Latest completed restore trial for each recorded database.</p>
      </div>
      <div className="refresh-area">
        <button className="secondary" disabled={status.loading} onClick={refresh}><span aria-hidden="true">↻ </span>{status.loading ? 'Refreshing…' : 'Refresh'}</button>
        {status.updated && <small>Updated {utcDate.format(status.updated)} UTC</small>}
      </div>
    </div>
    {status.error && <p role="alert" className="error-box">{status.error}{status.updated && ' Showing last successful results.'}</p>}
    {session?.role === 'operator' && <IntegrityCheck session={session} />}
    <section className="stats" aria-label="Latest verdict totals" aria-busy={status.loading}>
      {(['Passed', 'Failed', 'Error'] as const).map(type => (
        <div key={type} className="stat">
          <p><span className={`dot ${type.toLowerCase()}`} />
            {type === 'Passed' ? 'Recoverable' : type === 'Failed' ? 'Backup failed' : 'Trial error'}
          </p>
          <strong>{status.updated ? trials.filter(item => item.lastVerdict === type).length : '—'}</strong>
        </div>
      ))}
    </section>
    <section className="inventory" aria-labelledby="database-heading" aria-busy={status.loading}>
      <div className="inventory-heading">
        <div>
          <h2 id="database-heading">Databases</h2>
          <p role="status">{status.updated ? `${filtered.length} of ${trials.length} recorded` : 'Recorded database evidence'}</p>
        </div>
        <div className="filters">
          <label>Search
            <input type="search" placeholder="Database or namespace…" value={search}
              onChange={event => setSearch(event.target.value)} />
          </label>
          <label>Verdict
            <select value={verdict} onChange={event => setVerdict(event.target.value as Verdict | 'All')}>
              <option>All</option><option>Passed</option><option>Failed</option><option>Error</option>
            </select>
          </label>
        </div>
      </div>
      {status.loading && !status.updated ? <p role="status" className="empty">Loading evidence…</p> :
        filtered.length === 0 ? <p className="empty">
          {status.error && !status.updated ? 'Evidence is unavailable.' : trials.length ? 'No databases match your filters.' : 'No completed trials have been recorded yet.'}
        </p> : (
          <div className="table-scroll" tabIndex={0} role="region" aria-label="Database measurements, horizontally scrollable">
            <table role="table">
              <thead role="rowgroup"><tr role="row">
                {['Database', 'Engine', 'Last verdict', 'Data age', 'Recovery time', 'Last completed (UTC)'].map(name =>
                  <th scope="col" role="columnheader" key={name}>{name}</th>)}
              </tr></thead>
              <tbody role="rowgroup">{filtered.map(item => (
                <tr role="row" key={item.trial.uid}>
                  <th scope="row" role="rowheader">
                    <a className="run-link" href={`/runs/${item.lastRunId}`} onClick={event => navigate(event, `/runs/${item.lastRunId}`)}>
                      {item.trial.name}<span aria-hidden="true">↗</span>
                    </a><small>{item.trial.namespace}</small>
                  </th>
                  <td role="cell" data-label="Engine">{item.trial.engine} {item.trial.engineVersion}</td>
                  <td role="cell" data-label="Last verdict"><span className={`verdict ${item.lastVerdict.toLowerCase()}`}><span className="dot" />{item.lastVerdict}</span></td>
                  <td role="cell" data-label="Data age">{duration(item.dataAge?.seconds ?? null)}</td>
                  <td role="cell" data-label="Recovery time">{duration(item.recoveryTimeMillis === null ? null : item.recoveryTimeMillis / 1000)}</td>
                  <td role="cell" data-label="Last completed (UTC)">{utcDate.format(new Date(item.lastFinishedAt))}</td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        )}
    </section>
  </main>
}
