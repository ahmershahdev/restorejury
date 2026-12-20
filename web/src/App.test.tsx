import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, expect, test, vi } from 'vitest'
import { App } from './App'
import { duration, fetchTrials } from './evidence'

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
  expect(duration(90061)).toBe('1d 1h')
})
