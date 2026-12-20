import { expect, test, type Page } from '@playwright/test'
import AxeBuilder from '@axe-core/playwright'
import type { BrowserSession } from '../src/session'
import type { RunEvidence, TrialSummary } from '../src/evidence'

const runId = 'a8ecdf17-ce87-4e87-a90f-8496569ccd20'
const trial = { uid: 'fixture-trial', namespace: 'production', name: 'accounts', engine: 'PostgreSQL', engineVersion: '18' }
const run: RunEvidence = {
  id: runId, trial, runName: 'accounts-hourly', verdict: 'Passed', reason: 'All checks passed',
  startedAt: '2026-12-20T08:59:00Z', finishedAt: '2026-12-20T09:00:00Z',
  checks: [{ name: 'Account count', phase: 'Passed', reason: 'Expected rows matched', durationMillis: 42 }],
  phaseDurationsMillis: { Pending: 100, Fetching: 1500, Restoring: 30000, Checking: 1000, Cleaning: 2500 },
  dataAge: { newestDataAt: '2026-12-20T08:40:00Z', seconds: 1200 },
  events: [{ occurredAt: '2026-12-20T08:59:00Z', phase: 'Pending', message: 'Trial queued' },
    { occurredAt: '2026-12-20T09:00:00Z', phase: 'Passed', message: 'All checks passed' }],
}
const summary: TrialSummary = {
  trial, lastRunId: runId, lastVerdict: 'Passed', lastFinishedAt: run.finishedAt,
  recoveryTimeMillis: 32500, dataAge: run.dataAge,
}

test('rechecks the session when browser history restores cached evidence', async ({ page }) => {
  let authenticated = true
  await page.route('**/session', route => route.fulfill({ json: {
    oidcEnabled: true, authenticated, name: authenticated ? 'fixture-viewer' : null,
    role: authenticated ? 'viewer' : null, csrfToken: null, csrfHeader: null,
  } }))
  await page.route('**/api/v1/trials?*', route => route.fulfill({ json: { items: [summary], nextCursor: null } }))
  await page.goto('/dashboard')
  await expect(page.getByRole('link', { name: 'accounts' })).toBeVisible()
  authenticated = false
  const reloaded = page.waitForEvent('load')
  await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })))
  await reloaded
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'accounts' })).toHaveCount(0)
})

async function fixtures(page: Page, session: BrowserSession) {
  await page.route('**/session', route => route.fulfill({ json: session }))
  await page.route('**/api/v1/trials?*', route => route.fulfill({ json: { items: [summary], nextCursor: null } }))
  await page.route(`**/api/v1/runs/${runId}`, route => route.fulfill({ json: run }))
}

async function accessible(page: Page) {
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
  expect(results.violations).toEqual([])
}

test('keyboard navigation, accessible controls, contrast and report download', async ({ page }) => {
  await fixtures(page, { oidcEnabled: false, authenticated: false, name: null, role: null, csrfToken: null, csrfHeader: null })
  await page.route('**/api/v1/reports/**', route => route.fulfill({
    contentType: 'text/html', body: '<!doctype html><title>Fixture report</title><p>Recorded evidence</p>',
  }))
  await page.goto('/')
  await expect(page.getByLabel('Read token')).toBeVisible()
  await accessible(page)
  await page.keyboard.press('Tab')
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('main')).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(page.getByLabel('Read token')).toBeFocused()
  await page.keyboard.type('fixture-read-token-for-browser-testing')
  await page.keyboard.press('Enter')
  await expect(page.getByRole('heading', { name: 'Recovery overview.' })).toBeVisible()
  await expect(page.getByRole('main')).toBeFocused()
  await expect(page.getByRole('columnheader', { name: 'Data age' })).toBeVisible()
  expect(await page.getByRole('main').ariaSnapshot()).toContain('columnheader "Data age"')
  await accessible(page)
  await page.getByRole('searchbox').fill('missing')
  await expect(page.getByRole('status').filter({ hasText: '0 of 1 recorded' })).toBeVisible()
  await page.getByRole('searchbox').clear()
  await page.getByRole('link', { name: 'accounts' }).focus()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(`/runs/${runId}`)
  await expect(page.getByRole('heading', { name: 'Activity log' })).toBeVisible()
  await expect(page.getByRole('main')).toBeFocused()
  await expect(page.getByText('42ms', { exact: true })).toBeVisible()
  await accessible(page)
  const saving = page.waitForEvent('download')
  await page.getByRole('button', { name: 'Download report' }).click()
  expect((await saving).suggestedFilename()).toBe('restorejury-accounts-2026-12-20-2026-12-20.html')
})

test('mobile layout, role-aware action, reduced motion and selection styling', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await fixtures(page, { oidcEnabled: true, authenticated: true, name: 'fixture-operator', role: 'operator', csrfToken: 'fixture-csrf', csrfHeader: 'X-CSRF-TOKEN' })
  await page.route('**/api/v1/integrity/verify', route => {
    expect(route.request().headers()['x-csrf-token']).toBe('fixture-csrf')
    return route.fulfill({ json: { entries: 1, valid: true, headHash: 'a'.repeat(64) } })
  })
  await page.goto('/dashboard')
  await expect(page.getByText('fixture-operator · operator')).toBeVisible()
  await expect(page.getByText('20m 0s', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Databases' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  expect(await page.locator('h1').evaluate(element => getComputedStyle(element).userSelect)).toBe('none')
  expect(await page.locator('h2').first().evaluate(element => getComputedStyle(element).userSelect)).toBe('none')
  expect(await page.locator('body').evaluate(element => getComputedStyle(element, '::selection').backgroundColor)).toBe('rgb(182, 243, 107)')
  expect(await page.locator('html').evaluate(element => getComputedStyle(element).scrollbarWidth)).toBe('thin')
  await expect(page.getByRole('button', { name: 'Verify integrity' })).toHaveCSS('transition-duration', '0s')
  await page.getByRole('button', { name: 'Verify integrity' }).click()
  await expect(page.getByRole('status').filter({ hasText: 'Chain valid' })).toBeVisible()
  await accessible(page)
})

test('viewer accounts can inspect evidence and sign out with CSRF protection', async ({ page }) => {
  const session: BrowserSession = { oidcEnabled: true, authenticated: true, name: 'fixture-viewer', role: 'viewer', csrfToken: 'fixture-csrf', csrfHeader: 'X-CSRF-TOKEN' }
  await fixtures(page, session)
  await page.route('**/logout', route => {
    expect(route.request().headers()['x-csrf-token']).toBe('fixture-csrf')
    session.authenticated = false
    session.role = null
    session.csrfToken = null
    return route.fulfill({ status: 204 })
  })
  await page.goto('/dashboard')
  await expect(page.getByRole('link', { name: 'accounts' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Verify integrity' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible()
})
