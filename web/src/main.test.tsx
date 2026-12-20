// @vitest-environment jsdom
import { act, screen } from '@testing-library/react'
import { createRoot } from 'react-dom/client'
import { afterEach, expect, test, vi } from 'vitest'

vi.mock('react-dom/client', async importOriginal => {
  const original = await importOriginal<typeof import('react-dom/client')>()
  return { ...original, createRoot: vi.fn(original.createRoot) }
})

afterEach(() => {
  for (const result of vi.mocked(createRoot).mock.results) {
    if (result.type === 'return') act(() => result.value.unmount())
  }
  vi.clearAllMocks()
  vi.unstubAllGlobals()
  document.body.replaceChildren()
  vi.resetModules()
})

test('fails explicitly when the application mount node is absent', async () => {
  await expect(import('./main')).rejects.toThrow('Missing application root')
})

test('mounts the real application into the HTML entry point', async () => {
  const root = document.createElement('div')
  root.id = 'root'
  document.body.append(root)
  vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(Response.json({ oidcEnabled: false, authenticated: false }))))
  await act(async () => { await import('./main') })
  expect(await screen.findByLabelText('Read token')).toBeTruthy()
  expect(createRoot).toHaveBeenCalledWith(root)
})
