// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App } from './App'
import { EvidenceReportForm } from './EvidenceReportForm'
import { IntegrityCheck } from './IntegrityCheck'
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
