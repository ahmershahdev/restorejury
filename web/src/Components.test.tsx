// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App } from './App'
import { EvidenceReportForm } from './EvidenceReportForm'
import { IntegrityCheck } from './IntegrityCheck'
import { Overview } from './Overview'
import { RunDetail } from './RunDetail'
import type { RunEvidence, TrialSummary } from './evidence'
import type { BrowserSession } from './session'

const date = '2026-12-20T00:00:00Z'
const trial = { uid: 'trial', namespace: 'fixture', name: 'accounts', engine: 'PostgreSQL', engineVersion: '18' }
const run: RunEvidence = {
  id: 'run', trial, runName: 'trial-run', verdict: 'Passed', reason: 'All checks passed', startedAt: date,
  finishedAt: date, checks: [], phaseDurationsMillis: { Restoring: 1000 }, events: [],
  dataAge: { newestDataAt: date, seconds: 12 },
}
const summary: TrialSummary = { trial, lastRunId: 'run', lastVerdict: 'Passed', lastFinishedAt: date,
  dataAge: run.dataAge, recoveryTimeMillis: 1000 }
const session: BrowserSession = { oidcEnabled: true, authenticated: true, name: 'fixture', role: 'operator',
  csrfHeader: 'X-CSRF-TOKEN', csrfToken: 'csrf' }

beforeEach(() => {
  window.history.replaceState(null, '', '/')
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
})
afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('connects with a read token, filters, refreshes and navigates to a run', async () => {
  const fetch = vi.fn((path: string) => Promise.resolve(Response.json(path === '/session'
    ? { ...session, oidcEnabled: false, authenticated: false, role: null }
    : path.includes('/runs/') ? run : { items: [summary], nextCursor: null })))
  vi.stubGlobal('fetch', fetch)
  render(<App />)
  fireEvent.change(await screen.findByLabelText('Read token'), { target: { value: 'fixture-token-longer-than-32-characters' } })
  fireEvent.click(screen.getByRole('button', { name: /Open dashboard/ }))
  expect(await screen.findByText('1 of 1 recorded')).toBeTruthy()
  fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'unknown' } })
  expect(screen.getByText('No databases match your filters.')).toBeTruthy()
  fireEvent.change(screen.getByRole('searchbox'), { target: { value: 'accounts' } })
  fireEvent.change(screen.getByRole('combobox'), { target: { value: 'Failed' } })
  expect(screen.getByText('0 of 1 recorded')).toBeTruthy()
  fireEvent.change(screen.getByRole('combobox'), { target: { value: 'All' } })
  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }))
  await screen.findByText('1 of 1 recorded')
  fireEvent.click(await screen.findByRole('link', { name: /accounts/ }))
  expect(await screen.findByRole('heading', { name: 'accounts.' })).toBeTruthy()
  expect(screen.getByText('No checks were recorded for this run.')).toBeTruthy()
  expect(screen.getByText('Timestamped activity is unavailable for this run.')).toBeTruthy()
  fireEvent.click(screen.getByRole('link', { name: 'Overview' }))
  expect(await screen.findByRole('heading', { name: 'Recovery overview.' })).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }))
  expect((await screen.findByLabelText('Read token') as HTMLInputElement).value).toBe('')
  expect(fetch.mock.calls.some(([path]) => path.includes('/runs/run'))).toBe(true)
})

test('retries a failed evidence request and loads the correct run', async () => {
  const fetch = vi.fn().mockResolvedValueOnce(new Response('', { status: 503 })).mockResolvedValueOnce(Response.json(run))
  vi.stubGlobal('fetch', fetch)
  render(<RunDetail id="run" token={null} navigate={vi.fn()} />)
  expect((await screen.findByRole('alert')).textContent).toContain('503')
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByRole('heading', { name: 'accounts.' })).toBeTruthy()
  expect(fetch).toHaveBeenCalledTimes(2)
})

test('preserves a direct run link through token connection and history navigation', async () => {
  window.history.replaceState(null, '', '/runs/run')
  vi.stubGlobal('fetch', vi.fn((path: string) => Promise.resolve(Response.json(path === '/session'
    ? { ...session, oidcEnabled: false, authenticated: false, role: null }
    : path.includes('/runs/') ? { ...run, phaseDurationsMillis: {} } : { items: [summary], nextCursor: null }))))
  render(<App />)
  fireEvent.change(await screen.findByLabelText('Read token'), { target: { value: 'fixture-token-longer-than-32-characters' } })
  fireEvent.click(screen.getByRole('button', { name: /Open dashboard/ }))
  expect(await screen.findByRole('heading', { name: 'accounts.' })).toBeTruthy()
  expect(window.location.pathname).toBe('/runs/run')
  expect(within(screen.getByRole('region', { name: 'Run measurements' })).getByText('Unavailable')).toBeTruthy()
  act(() => {
    window.history.replaceState(null, '', '/dashboard')
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
  expect(await screen.findByText('1 of 1 recorded')).toBeTruthy()
})

test.each([
  [200, { entries: 2, valid: true, headHash: 'hash' }, 'Chain valid'],
  [200, { entries: 2, valid: false, headHash: null }, 'Chain invalid'],
  [429, {}, 'Request limit reached. Retry in a few seconds.'],
  [503, {}, 'Verification request returned 503.'],
] as const)('displays integrity verification result for HTTP %s', async (status, body, message) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json(body, { status })))
  render(<IntegrityCheck session={session} />)
  fireEvent.click(screen.getByRole('button', { name: 'Verify integrity' }))
  expect(await screen.findByText(message)).toBeTruthy()
})

test('downloads a JSON evidence report for the selected date range', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response('{}'))
  vi.stubGlobal('fetch', fetch)
  const create = vi.fn().mockReturnValue('blob:fixture')
  const revoke = vi.fn()
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL: create, revokeObjectURL: revoke }))
  const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
    expect(this.download).toBe('restorejury-accounts-2026-12-19-2026-12-21.json')
  })
  render(<EvidenceReportForm run={run} token="fixture-token" />)
  const report = within(screen.getByRole('region', { name: 'Evidence report' }))
  fireEvent.change(report.getByLabelText('From'), { target: { value: '2026-12-19' } })
  fireEvent.change(report.getByLabelText('To'), { target: { value: '2026-12-21' } })
  fireEvent.change(report.getByRole('combobox'), { target: { value: 'json' } })
  fireEvent.click(report.getByRole('button', { name: 'Download report' }))
  await waitFor(() => expect(download).toHaveBeenCalledOnce())
  expect(fetch.mock.calls[0][0]).toBe('/api/v1/reports/trial?from=2026-12-19&to=2026-12-21&format=json')
  expect(fetch.mock.calls[0][1].headers.Authorization).toBe('Bearer fixture-token')
  await waitFor(() => expect(revoke).toHaveBeenCalledWith('blob:fixture'), { timeout: 2000 })
})

test.each([[413, 'Choose a shorter date range for this report.'], [503, 'Report request returned 503.']] as const)(
  'reports download HTTP %s errors', async (status, message) => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status })))
    render(<EvidenceReportForm run={run} token={null} />)
    fireEvent.click(screen.getByRole('button', { name: 'Download report' }))
    expect((await screen.findByRole('alert')).textContent).toBe(message)
  },
)

test('reports a failed refresh while retaining the last successful inventory', async () => {
  const fetch = vi.fn().mockResolvedValueOnce(Response.json({ items: [summary], nextCursor: null }))
    .mockRejectedValueOnce(new Error('Connection lost'))
  vi.stubGlobal('fetch', fetch)
  render(<Overview token={null} session={null} navigate={vi.fn()} />)
  expect(await screen.findByText('1 of 1 recorded')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }))
  expect((await screen.findByRole('alert')).textContent).toContain('Showing last successful results.')
  expect(screen.getByRole('link', { name: /accounts/ })).toBeTruthy()
})

test('displays initial inventory failure and supports recovery', async () => {
  const fetch = vi.fn().mockRejectedValueOnce('network failure')
    .mockResolvedValueOnce(Response.json({ items: [{ ...summary, dataAge: null, recoveryTimeMillis: null }], nextCursor: null }))
  vi.stubGlobal('fetch', fetch)
  render(<Overview token={null} session={session} navigate={vi.fn()} />)
  expect(await screen.findByText('Evidence is unavailable.')).toBeTruthy()
  expect(screen.getByRole('alert').textContent).toBe('Unable to load evidence.')
  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }))
  expect(await screen.findByText('1 of 1 recorded')).toBeTruthy()
  expect(screen.getAllByText('Unavailable')).toHaveLength(2)
})

test('uses generic messages for non-Error failures', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue('network failure'))
  const integrity = render(<IntegrityCheck session={session} />)
  fireEvent.click(screen.getByRole('button', { name: 'Verify integrity' }))
  expect(await screen.findByText('Verification failed.')).toBeTruthy()
  integrity.unmount()
  const report = render(<EvidenceReportForm run={run} token={null} />)
  fireEvent.click(screen.getByRole('button', { name: 'Download report' }))
  expect(await screen.findByText('Report download failed.')).toBeTruthy()
  report.unmount()
  render(<RunDetail id="run" token={null} navigate={vi.fn()} />)
  expect(await screen.findByText('Unable to load this run.')).toBeTruthy()
})

test.each([true, false])('cancels stale evidence and report operations on unmount', async succeed => {
  for (const component of [<Overview token={null} session={null} navigate={vi.fn()} />,
    <RunDetail id="run" token={null} navigate={vi.fn()} />, <EvidenceReportForm run={run} token={null} />]) {
    let resolve!: (response: Response) => void
    let reject!: (reason: Error) => void
    const pending = new Promise<Response>((accept, decline) => { resolve = accept; reject = decline })
    const fetch = vi.fn().mockReturnValue(pending)
    vi.stubGlobal('fetch', fetch)
    const view = render(component)
    const button = screen.queryByRole('button', { name: 'Download report' })
    if (button) fireEvent.click(button)
    await waitFor(() => expect(fetch).toHaveBeenCalledOnce())
    view.unmount()
    expect(fetch.mock.calls[0][1].signal.aborted).toBe(true)
    await act(async () => {
      if (succeed) resolve(Response.json({ items: [], nextCursor: null }))
      else reject(new Error('aborted'))
    })
  }
})
