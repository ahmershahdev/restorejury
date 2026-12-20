import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, expect, test, vi } from 'vitest'
import { App } from './App'
import { duration, fetchTrials } from './evidence'
import { RunContent } from './RunDetail'

afterEach(() => vi.unstubAllGlobals())

test('renders the branded connection form with an accessible password input', () => {
  const page = renderToStaticMarkup(<App />)
  expect(page).toContain('Confidence begins')
  expect(page).toContain('for="read-token"')
  expect(page).toContain('type="password"')
  expect(page).toContain('Paste your read token')
})

test('loads every evidence page and bypasses the browser cache', async () => {
  const fetch = vi.fn().mockResolvedValueOnce(Response.json({ items: [], nextCursor: 'next' }))
    .mockResolvedValueOnce(Response.json({ items: [], nextCursor: null }))
  vi.stubGlobal('fetch', fetch)
  const signal = new AbortController().signal
  await expect(fetchTrials('fixture', signal)).resolves.toEqual([])
  expect(fetch.mock.calls[1][0]).toBe('/api/v1/trials?limit=100&cursor=next')
  expect(fetch.mock.calls[1][1]).toMatchObject({ cache: 'no-store', signal, headers: { Authorization: 'Bearer fixture' } })
})

test('distinguishes unavailable and zero durations', () => {
  expect(duration(null)).toBe('Unavailable')
  expect(duration(0)).toBe('0s')
  expect(duration(0.042)).toBe('42ms')
  expect(duration(90061)).toBe('1d 1h')
})

test('renders run phase measurements, checks and escaped activity', () => {
  const page = renderToStaticMarkup(<RunContent run={{
    id: 'fixture', trial: { uid: 'trial', namespace: 'default', name: 'accounts', engine: 'PostgreSQL', engineVersion: '18' },
    runName: 'restore-fixture', verdict: 'Passed', reason: 'All checks passed', startedAt: null,
    finishedAt: '2026-12-20T00:00:01Z', checks: [{ name: 'rows', phase: 'Passed', reason: 'Matched', durationMillis: 5 }],
    phaseDurationsMillis: { Fetching: 1000, Restoring: 2000 }, dataAge: null,
    events: [{ occurredAt: '2026-12-20T00:00:01Z', phase: 'Passed', message: '<script>fixture</script>' }],
  }} />)
  expect(page).toContain('Phase timings')
  expect(page).toContain('Check results')
  expect(page).toContain('Activity log')
  expect(page).toContain('3s')
  expect(page).toContain('&lt;script&gt;fixture&lt;/script&gt;')
})
