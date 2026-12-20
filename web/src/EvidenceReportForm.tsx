import { useEffect, useRef, useState, type FormEvent } from 'react'
import type { RunEvidence } from './evidence'

export function EvidenceReportForm({ run, token }: { run: RunEvidence; token: string | null }) {
  const date = run.finishedAt.slice(0, 10)
  const [from, setFrom] = useState(date)
  const [to, setTo] = useState(date)
  const [format, setFormat] = useState<'json' | 'html'>('html')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const request = useRef<AbortController | null>(null)
  useEffect(() => () => request.current?.abort(), [])

  async function download(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    setPending(true)
    setError('')
    try {
      const params = new URLSearchParams({ from, to, format })
      const headers: Record<string, string> = {}
      if (token) headers.Authorization = `Bearer ${token}`
      const response = await fetch(`/api/v1/reports/${encodeURIComponent(run.trial.uid)}?${params}`, {
        headers, credentials: 'same-origin', cache: 'no-store', signal: controller.signal,
      })
      if (response.status === 413) throw new Error('Choose a shorter date range for this report.')
      if (!response.ok) throw new Error(`Report request returned ${response.status}.`)
      const blob = await response.blob()
      if (controller.signal.aborted) return
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      const name = run.trial.name.replace(/[^a-zA-Z0-9._-]+/g, '-').slice(0, 60)
      link.href = url
      link.download = `restorejury-${name}-${from}-${to}.${format}`
      link.click()
      window.setTimeout(() => URL.revokeObjectURL(url), 1000)
    } catch (failure) {
      if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : 'Report download failed.')
    } finally {
      if (!controller.signal.aborted) setPending(false)
    }
  }

  return <section className="detail-panel report-panel" aria-labelledby="report-heading">
    <h2 id="report-heading">Evidence report</h2>
    <p>Download this database’s evidence for an inclusive UTC date range.</p>
    <form onSubmit={download} className="report-form">
      <label>From<input type="date" required value={from} max={to} onChange={event => setFrom(event.target.value)} /></label>
      <label>To<input type="date" required value={to} min={from} onChange={event => setTo(event.target.value)} /></label>
      <label>Format<select value={format} onChange={event => setFormat(event.target.value as 'json' | 'html')}><option value="html">Printable HTML</option><option value="json">JSON</option></select></label>
      <button type="submit" className="primary" disabled={pending}>{pending ? 'Preparing…' : 'Download report'}</button>
    </form>
    {error && <p role="alert" className="error-box">{error}</p>}
  </section>
}
