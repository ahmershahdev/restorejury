// @vitest-environment jsdom
/// <reference types="vitest/jsdom" />
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { App } from './App'
import type { BrowserSession } from './session'

const signedIn: BrowserSession = { oidcEnabled: true, authenticated: true, name: 'fixture', role: 'operator',
  csrfHeader: 'X-CSRF-TOKEN', csrfToken: 'csrf' }
const signedOut: BrowserSession = { ...signedIn, authenticated: false, name: null, role: null,
  csrfHeader: null, csrfToken: null }

beforeEach(() => {
  window.history.replaceState(null, '', '/')
  vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
})
afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('displays a failed sign-in and retries a temporary service failure', async () => {
  window.history.replaceState(null, '', '/?signin=failed')
  const fetch = vi.fn().mockRejectedValueOnce(new TypeError('Network failed'))
    .mockResolvedValueOnce(new Response('', { status: 503 })).mockResolvedValueOnce(Response.json(signedOut))
  vi.stubGlobal('fetch', fetch)
  render(<App />)
  expect((await screen.findByRole('alert')).textContent).toBe('Unable to connect to the evidence service.')
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByText('Unable to load sign-in options.')).toBeTruthy()
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }))
  expect(await screen.findByText('Sign-in failed. Please try again.')).toBeTruthy()
  expect(screen.getByRole('link', { name: /Sign in/ }).getAttribute('href')).toBe('/oauth2/authorization/restorejury')
})

test('shows an authenticated user with no assigned access role', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json({ ...signedIn, role: null })))
  render(<App />)
  expect(await screen.findByRole('alert')).toBeTruthy()
  expect(screen.getByText('fixture')).toBeTruthy()
  expect(screen.queryByRole('link', { name: /Open dashboard/ })).toBeNull()
})

test('requests a reload for a restored browser page with cached evidence', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json(signedOut)))
  const error = vi.fn()
  jsdom.virtualConsole.on('jsdomError', error)
  render(<App />)
  try {
    await screen.findByRole('link', { name: /Sign in/ })
    window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))
    expect(error).toHaveBeenCalledWith(expect.objectContaining({ message: expect.stringMatching(/not implemented.*navigation/i) }))
  } finally {
    jsdom.virtualConsole.off('jsdomError', error)
  }
})

test('opens the assigned user dashboard and handles browser history', async () => {
  vi.stubGlobal('fetch', vi.fn((path: string) => Promise.resolve(Response.json(path === '/session'
    ? signedIn : { items: [], nextCursor: null }))))
  render(<App />)
  expect(await screen.findByText('Your operator session is ready.')).toBeTruthy()
  const link = screen.getByRole('link', { name: /Open dashboard/ })
  fireEvent.click(link, { ctrlKey: true })
  expect(window.location.pathname).toBe('/')
  fireEvent.click(link)
  expect(await screen.findByText('No completed trials have been recorded yet.')).toBeTruthy()
  expect(screen.getByRole('button', { name: 'Verify integrity' })).toBeTruthy()
  expect(document.title).toBe('Recovery overview | RestoreJury')
  act(() => {
    window.history.replaceState(null, '', '/')
    window.dispatchEvent(new PopStateEvent('popstate'))
  })
  expect(await screen.findByText('Your operator session is ready.')).toBeTruthy()
  window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: false }))
})

test.each([signedIn, signedOut])('rechecks the session before sign-out', async current => {
  const fetch = vi.fn().mockResolvedValueOnce(Response.json(signedIn)).mockResolvedValueOnce(Response.json(current))
    .mockResolvedValueOnce(new Response(null, { status: 204 }))
  vi.stubGlobal('fetch', fetch)
  render(<App />)
  fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }))
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(current.authenticated ? 3 : 2))
  if (current.authenticated) expect(fetch.mock.calls[2][0]).toBe('/logout')
  expect(window.location.pathname).toBe('/')
})

test.each([new Response('', { status: 503 }), 'network failure'])('recovers after a failed sign-out', async failure => {
  const fetch = vi.fn().mockResolvedValueOnce(Response.json(signedIn)).mockResolvedValueOnce(Response.json(signedIn))
  if (failure instanceof Response) fetch.mockResolvedValueOnce(failure)
  else fetch.mockRejectedValueOnce(failure)
  vi.stubGlobal('fetch', fetch)
  render(<App />)
  fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }))
  const message = failure instanceof Response ? 'Sign-out failed. Please try again.' : 'Sign-out failed.'
  expect(await screen.findByText(message)).toBeTruthy()
  expect((screen.getByRole('button', { name: 'Sign out' }) as HTMLButtonElement).disabled).toBe(false)
})

test('shows a sign-out error while remaining in the dashboard', async () => {
  window.history.replaceState(null, '', '/dashboard')
  const fetch = vi.fn((path: string) => Promise.resolve(path === '/session' ? Response.json(signedIn)
    : path === '/logout' ? new Response('', { status: 503 }) : Response.json({ items: [], nextCursor: null })))
  vi.stubGlobal('fetch', fetch)
  render(<App />)
  fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }))
  expect(await screen.findByRole('alert')).toBeTruthy()
  expect(screen.getByRole('heading', { name: 'Recovery overview.' })).toBeTruthy()
})

test.each([true, false])('aborts pending sign-in discovery when unmounted', async succeed => {
  let resolve!: (value: Response) => void
  let reject!: (reason: Error) => void
  const pending = new Promise<Response>((accept, decline) => { resolve = accept; reject = decline })
  const fetch = vi.fn().mockReturnValue(pending)
  vi.stubGlobal('fetch', fetch)
  const view = render(<App />)
  await waitFor(() => expect(fetch).toHaveBeenCalledOnce())
  const signal = fetch.mock.calls[0][1].signal as AbortSignal
  view.unmount()
  expect(signal.aborted).toBe(true)
  await act(async () => {
    if (succeed) resolve(Response.json(signedIn))
    else reject(new Error('Aborted'))
  })
})
