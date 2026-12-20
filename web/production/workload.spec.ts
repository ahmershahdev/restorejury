import { expect, test, request, type APIRequestContext, type Page } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { setTimeout as delay } from 'node:timers/promises'

const base = process.env.RESTOREJURY_TEST_URL ?? 'http://api:8080'
const date = new Date().toISOString().slice(0, 10)
const finishedAt = `${date}T00:00:02Z`
const total = 104
const account = (index: number) => `database-${String(index).padStart(3, '0')}`
const verdicts = ['Passed', 'Failed', 'Error'] as const
const records = Array.from({ length: total }, (_, index) => ({
  id: randomUUID(), trial: {
    uid: account(index), namespace: 'fixture', name: account(index), generation: 1,
    engine: index % 2 ? 'MySQL' : 'PostgreSQL', engineVersion: index % 2 ? '8.4' : '18',
    schedule: '0 2 * * *', timeZone: 'UTC', timeLimitSeconds: 600,
  },
  runName: `${account(index)}-run`, verdict: verdicts[index % 3], reason: 'Synthetic restore evidence',
  startedAt: `${date}T00:00:00Z`, finishedAt,
  checks: [{ name: 'Account count', phase: verdicts[index % 3], reason: 'Synthetic check', durationMillis: 20 }],
  phaseDurationsMillis: { Pending: 10, Fetching: 250, Restoring: 1000, Checking: 100, Cleaning: 200 },
  dataAge: { newestDataAt: `${date}T00:00:00Z`, seconds: 2 },
  events: [{ occurredAt: finishedAt, phase: verdicts[index % 3], message: 'Trial completed' }],
}))
const updates = Array.from({ length: 5 }, (_, index) => Array.from({ length: 10 }, (_, iteration) => {
  const source = records[index]
  const verdict = verdicts[(index + 1) % 3]
  const startedAt = `${date}T00:01:${String(iteration * 3).padStart(2, '0')}Z`
  const finishedAt = new Date(Date.parse(startedAt) + 2000).toISOString()
  return { ...source, id: randomUUID(), runName: `${source.runName}-${iteration}`, verdict, startedAt, finishedAt,
    checks: [{ ...source.checks[0], phase: verdict }],
    events: [{ ...source.events[0], phase: verdict, occurredAt: finishedAt }] }
}))

async function ingest(writer: APIRequestContext, data: unknown) {
  for (let attempt = 0; attempt < 10; attempt++) {
    const response = await writer.post('/internal/v1/evidence', { data })
    if (response.status() !== 429) return response.status()
    await delay(1000 * Number(response.headers()['retry-after'] ?? 1))
  }
  throw new Error('Ingestion did not recover from rate limiting')
}

async function smoke() {
  const publicClient = await request.newContext({ baseURL: base })
  const writer = await request.newContext({ baseURL: base, extraHTTPHeaders: { Authorization: `Bearer ${process.env.TEST_INGEST_TOKEN}` } })
  const reader = await request.newContext({ baseURL: base, extraHTTPHeaders: { Authorization: `Bearer ${process.env.TEST_READ_TOKEN}` } })
  try {
    expect((await publicClient.get('/actuator/health')).ok()).toBeTruthy()
    const first = await publicClient.get('/')
    const second = await publicClient.get('/')
    expect(first.headers()['content-security-policy']).toContain("'strict-dynamic'")
    expect(first.headers()['content-security-policy']).not.toBe(second.headers()['content-security-policy'])
    for (const path of ['/favicon.svg', '/robots.txt', '/sitemap.xml', '/llms.txt', '/llms-full.txt']) {
      expect((await publicClient.get(path)).ok()).toBeTruthy()
    }
    expect((await publicClient.get('/api/v1/trials')).status()).toBe(401)
    expect((await reader.post('/internal/v1/evidence', { data: records[0] })).status()).toBe(401)
    expect((await writer.post('/internal/v1/evidence', { data: { invalid: 'evidence' } })).status()).toBe(400)
    expect((await writer.post('/internal/v1/evidence', { data: { oversized: 'x'.repeat(525_000) } })).status()).toBe(413)
    const firstRace = await Promise.all(Array.from({ length: 5 }, () => ingest(writer, records[0])))
    expect(firstRace.sort()).toEqual([201, 204, 204, 204, 204])
    for (let index = 1; index < records.length; index += 5) {
      const statuses = await Promise.all(records.slice(index, index + 5).map(record => ingest(writer, record)))
      expect(statuses.every(status => status === 201)).toBeTruthy()
    }
    const duplicates = await Promise.all(Array.from({ length: 5 }, () => ingest(writer, records[0])))
    expect(duplicates).toEqual([204, 204, 204, 204, 204])
    expect(await ingest(writer, { ...records[0], reason: 'Conflicting immutable evidence' })).toBe(409)
    const page = await reader.get('/api/v1/runs?limit=100')
    const next = await page.json()
    expect(next.items).toHaveLength(100)
    const final = await (await reader.get(`/api/v1/runs?limit=100&cursor=${encodeURIComponent(next.nextCursor)}`)).json()
    expect(new Set([...next.items, ...final.items].map(item => item.id)).size).toBe(total)
    expect((await reader.get('/api/v1/runs?limit=101')).status()).toBe(400)
    expect((await reader.get('/api/v1/runs?cursor=invalid')).status()).toBe(400)
    const injection = await reader.get(`/api/v1/runs?trialUid=${encodeURIComponent("' OR 1=1 --")}`)
    expect((await injection.json()).items).toEqual([])
    expect((await reader.get('/api/v1/openapi.yaml')).ok()).toBeTruthy()
    expect((await reader.get('/api/v1/verdicts?verdict=Failed&limit=1')).ok()).toBeTruthy()
    expect((await reader.get('/api/v1/runs/00000000-0000-0000-0000-000000000000')).status()).toBe(404)
    await expect.poll(async () => await (await reader.get('/actuator/prometheus')).text(),
      { timeout: 40_000, intervals: [1000, 3000] }).toContain('restorejury_trial_last_verdict')
    console.log(`Smoke: ${total} records, duplicate and conflict checks, pagination, security and metrics`)
  } finally {
    await Promise.all([publicClient.dispose(), writer.dispose(), reader.dispose()])
  }
}

async function signIn(page: Page, index: number) {
  page.setDefaultTimeout(15_000)
  await page.goto(base)
  await page.getByRole('link', { name: 'Sign in' }).click()
  await page.locator('input[name=username]').fill(`user-${index}`)
  await page.locator('input[name=password]').fill(process.env.TEST_PASSWORD!)
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Recovery overview.' })).toBeVisible({ timeout: 30_000 })
  await expect(page.getByText(`${total} of ${total} recorded`)).toBeVisible()
  await expect(page.getByText(`user-${index} · ${index < 3 ? 'viewer' : 'operator'}`)).toBeVisible()
  console.log(`user-${index}: authenticated`)
}

async function downloadReport(page: Page, format: 'json' | 'html') {
  await page.getByRole('region', { name: 'Evidence report' }).getByRole('combobox').selectOption(format)
  const download = page.waitForEvent('download', { timeout: 15_000 }).catch(() => null)
  const response = page.waitForResponse(result => result.url().includes('/api/v1/reports/'), { timeout: 15_000 })
  await page.getByRole('button', { name: 'Download report' }).click()
  expect((await response).status(), `report response for ${format}`).toBe(200)
  const saved = await download
  expect(saved, `browser did not download the ${format} evidence report`).not.toBeNull()
  return readFile((await saved!.path())!, 'utf8')
}

async function workflow(page: Page, index: number) {
  await page.getByRole('searchbox').fill(account(index))
  await expect(page.getByRole('link', { name: account(index) })).toBeVisible()
  await page.getByRole('combobox').selectOption(verdicts[(index + 1) % 3])
  await expect(page.getByText('0 of 104 recorded')).toBeVisible()
  await page.getByRole('combobox').selectOption('All')
  await page.getByRole('button', { name: 'Refresh' }).click()
  await expect(page.getByRole('link', { name: account(index) })).toBeVisible()
  await page.getByRole('link', { name: account(index) }).click()
  await expect(page.getByRole('heading', { name: 'Activity log' })).toBeVisible()
  await expect(page.getByText('Account count')).toBeVisible()
  await expect(page.getByText('20ms')).toBeVisible()
  console.log(`user-${index}: run details loaded`)
  const report = JSON.parse(await downloadReport(page, 'json'))
  expect(report.trial.uid).toBe(account(index))
  expect(report.entries[0].evidence.id).toBe(records[index].id)
  expect(report.chain.valid).toBe(true)
  expect(await downloadReport(page, 'html')).toContain(account(index))
  await page.getByRole('link', { name: 'Overview' }).click()
  await expect(page.getByRole('heading', { name: 'Recovery overview.' })).toBeVisible()
  const session = await (await page.request.get(base + '/session')).json()
  expect(session.name).toBe(`user-${index}`)
  if (index < 3) {
    await expect(page.getByRole('button', { name: 'Verify integrity' })).toHaveCount(0)
    expect((await page.request.post(base + '/api/v1/integrity/verify', {
      headers: { [session.csrfHeader]: session.csrfToken },
    })).status()).toBe(403)
  } else {
    await page.getByRole('button', { name: 'Verify integrity' }).click()
    await expect(page.getByText('Chain valid')).toBeVisible()
    for (const status of [200, 200, 429]) {
      expect((await page.request.post(base + '/api/v1/integrity/verify', {
        headers: { [session.csrfHeader]: session.csrfToken },
      })).status()).toBe(status)
    }
  }
  console.log(`user-${index}: dashboard, filters, refresh, run details, JSON/HTML reports and role checks passed`)
}

test('five isolated OIDC users complete workflows and sustain concurrent traffic', async ({ browser }) => {
  await smoke()
  const contexts = await Promise.all(Array.from({ length: 5 }, (_, index) =>
    browser.newContext({ viewport: index === 0 ? { width: 390, height: 844 } : { width: 1440, height: 900 } })))
  try {
    const pages = await Promise.all(contexts.map(context => context.newPage()))
    const errors: string[] = []
    pages.forEach((page, index) => {
      page.on('pageerror', error => errors.push(`user-${index}: ${error.message}`))
      page.on('console', message => {
        if (message.type() === 'error') console.log(`user-${index} browser: ${message.text()}`)
      })
    })
    await Promise.all(pages.map(async (page, index) => {
      await delay(index * 900)
      await signIn(page, index)
    }))
    await Promise.all(pages.map(workflow))
    expect(errors).toEqual([])

    const timings: number[] = []
    const writer = await request.newContext({ baseURL: base, extraHTTPHeaders: { Authorization: `Bearer ${process.env.TEST_INGEST_TOKEN}` } })
    try {
      await Promise.all([...pages.map(async (page, index) => {
        for (let iteration = 0; iteration < 60; iteration++) {
          const start = performance.now()
          const response = await page.request.get(base + `/api/v1/runs/${records[index].id}`)
          expect(response.status()).toBe(200)
          timings.push(performance.now() - start)
          await response.dispose()
          await delay(600)
        }
      }), ...updates.map(async runs => {
        for (const run of runs) {
          expect(await ingest(writer, run)).toBe(201)
          await delay(1000)
        }
      })])
    } finally {
      await writer.dispose()
    }
    timings.sort((a, b) => a - b)
    const p95 = timings[Math.ceil(timings.length * 0.95) - 1]
    expect(p95).toBeLessThan(5000)
    console.log(`Mixed workload: ${timings.length} successful reads, ${updates.flat().length} new runs, p95 ${Math.round(p95)} ms`)

    await Promise.all(pages.map(async (page, index) => {
      const newest = updates[index].at(-1)!
      await page.getByRole('searchbox').fill(account(index))
      await page.getByRole('button', { name: 'Refresh' }).click()
      await expect(page.getByRole('link', { name: account(index) })).toHaveAttribute('href', `/runs/${newest.id}`)
      const report = await (await page.request.get(base + `/api/v1/reports/${account(index)}?from=${date}&to=${date}&format=json`)).json()
      expect(report.entries).toHaveLength(11)
      expect(report.chain.valid).toBe(true)
      expect(report.chain.entries).toBe(total + updates.flat().length)
    }))

    const burst = (await Promise.all(pages.map(page => Promise.all(Array.from({ length: 100 }, async () => {
      const response = await page.request.get(base + '/api/v1/trials?limit=1')
      const status = response.status()
      if (status === 429) {
        expect(Number(response.headers()['retry-after'])).toBeGreaterThan(0)
        expect(response.headers()['cache-control']).toContain('no-store')
      }
      await response.dispose()
      return status
    }))))).flat()
    expect(burst.every(status => status === 200 || status === 429)).toBeTruthy()
    expect(burst).toContain(429)
    expect(burst).toContain(200)
    console.log(`Burst: ${burst.filter(status => status === 200).length} successful, ${burst.filter(status => status === 429).length} throttled`)
    await delay(2000)
    expect((await pages[0].request.get(base + '/api/v1/trials?limit=1')).status()).toBe(200)

    for (const page of pages) {
      await page.getByRole('button', { name: 'Sign out' }).click()
      await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible()
      expect((await page.request.get(base + '/api/v1/trials')).status()).toBe(401)
    }
    expect(errors).toEqual([])
  } finally {
    await Promise.allSettled(contexts.map(context => context.close()))
  }
})
