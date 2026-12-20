import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, expect, test, vi } from 'vitest'
import { App, TokenForm } from './App'
import { duration, fetchEvidence, fetchTrials } from './evidence'
import { RunContent } from './RunDetail'
import { loadSession, sessionPost } from './session'

afterEach(() => vi.unstubAllGlobals())

test('renders the branded connection form with an accessible password input', () => {
  const page = renderToStaticMarkup(<App />)
  expect(page).toContain('Confidence begins')
  expect(page).toContain('Checking sign-in options')
  const form = renderToStaticMarkup(<TokenForm token="" setToken={() => {}} connect={() => {}} />)
  expect(form).toContain('for="read-token"')
  expect(form).toContain('type="password"')
  expect(form).toContain('Paste your read token')
})

test('uses the same-origin session and supplies its CSRF header', async () => {
  const session = { oidcEnabled: true, authenticated: true, name: 'fixture', role: 'operator' as const, csrfToken: 'csrf', csrfHeader: 'X-CSRF-TOKEN' }
  const fetch = vi.fn().mockResolvedValueOnce(Response.json(session)).mockResolvedValueOnce(Response.json({ valid: true }))
  vi.stubGlobal('fetch', fetch)
  const signal = new AbortController().signal
  await expect(loadSession(signal)).resolves.toEqual(session)
  await sessionPost('/api/v1/integrity/verify', session)
  expect(fetch.mock.calls[1][1]).toMatchObject({ method: 'POST', credentials: 'same-origin', cache: 'no-store', headers: { 'X-CSRF-TOKEN': 'csrf' } })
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

test('reports a rate-limit retry interval from the API', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status: 429, headers: { 'Retry-After': '12' } })))
  await expect(fetchTrials(null, new AbortController().signal)).rejects.toThrow('Retry in 12 seconds')
})

test.each([
  [401, 'fixture', 'Your read token was rejected'],
  [403, null, 'Your session cannot access evidence'],
  [429, null, 'Retry in a few seconds'],
  [503, null, 'The evidence API returned 503'],
] as const)('reports evidence HTTP %s errors', async (status, token, message) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status })))
  await expect(fetchEvidence('trials', token, new AbortController().signal)).rejects.toThrow(message)
})

test('deduplicates inventory and detects a repeated cursor', async () => {
  const first = { trial: { uid: 'trial' }, lastRunId: 'first' }
  const latest = { trial: { uid: 'trial' }, lastRunId: 'second' }
  const fetch = vi.fn().mockResolvedValueOnce(Response.json({ items: [first], nextCursor: 'next' }))
    .mockResolvedValueOnce(Response.json({ items: [latest], nextCursor: null }))
  vi.stubGlobal('fetch', fetch)
  await expect(fetchTrials(null, new AbortController().signal)).resolves.toEqual([latest])
  fetch.mockImplementation(() => Promise.resolve(Response.json({ items: [], nextCursor: 'same' })))
  await expect(fetchTrials(null, new AbortController().signal)).rejects.toThrow('repeated page')
})

test.each([[60, '1m 0s'], [3599, '59m 59s'], [3600, '1h 0m'], [86399, '23h 59m']] as const)(
  'formats %s seconds as %s', (seconds, expected) => expect(duration(seconds)).toBe(expected),
)

test.each([[429, 'Request limit reached'], [503, 'Unable to load sign-in options']] as const)(
  'reports session HTTP %s errors', async (status, message) => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', { status })))
    await expect(loadSession(new AbortController().signal)).rejects.toThrow(message)
  },
)

test.each([
  { authenticated: false, csrfHeader: 'X-CSRF-TOKEN', csrfToken: 'csrf' },
  { authenticated: true, csrfHeader: null, csrfToken: 'csrf' },
  { authenticated: true, csrfHeader: 'X-CSRF-TOKEN', csrfToken: null },
])('rejects a missing or expired CSRF session before sending a request', async fields => {
  const fetch = vi.fn()
  vi.stubGlobal('fetch', fetch)
  await expect(sessionPost('/logout', { oidcEnabled: true, name: 'fixture', role: 'viewer', ...fields }))
    .rejects.toThrow('Your session has expired')
  expect(fetch).not.toHaveBeenCalled()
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
