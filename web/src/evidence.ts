export type Verdict = 'Passed' | 'Failed' | 'Error'

export interface TrialSummary {
  trial: { uid: string; namespace: string; name: string; engine: string; engineVersion: string }
  lastRunId: string
  lastVerdict: Verdict
  lastFinishedAt: string
  dataAge: { newestDataAt: string; seconds: number } | null
  recoveryTimeMillis: number | null
}

export type Phase = 'Pending' | 'Fetching' | 'Restoring' | 'Checking' | 'Cleaning' | Verdict

export interface RunEvidence {
  id: string
  trial: TrialSummary['trial']
  runName: string
  verdict: Verdict
  reason: string
  startedAt: string | null
  finishedAt: string
  checks: { name: string; phase: Verdict; reason: string; durationMillis: number }[]
  phaseDurationsMillis: Partial<Record<Phase, number>>
  dataAge: TrialSummary['dataAge']
  events?: { occurredAt: string; phase: Phase; message: string }[]
}

interface Page<T> { items: T[]; nextCursor: string | null }

export async function fetchEvidence<T>(path: string, token: string | null, signal: AbortSignal): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  const response = await fetch(`/api/v1/${path}`, {
    headers,
    credentials: 'same-origin',
    cache: 'no-store',
    signal,
  })
  if (response.status === 401 || response.status === 403) {
    throw new Error(token ? 'Your read token was rejected. Disconnect and enter a valid token.' : 'Your session cannot access evidence. Sign in again.')
  }
  if (response.status === 429) throw new Error(`Request limit reached. Retry in ${response.headers.get('Retry-After') ?? 'a few'} seconds.`)
  if (!response.ok) throw new Error(`The evidence API returned ${response.status}.`)
  return response.json() as Promise<T>
}

export async function fetchTrials(token: string | null, signal: AbortSignal): Promise<TrialSummary[]> {
  const items = new Map<string, TrialSummary>()
  const cursors = new Set<string>()
  let cursor: string | null = null
  do {
    const params = new URLSearchParams({ limit: '100' })
    if (cursor) params.set('cursor', cursor)
    const page: Page<TrialSummary> = await fetchEvidence(`trials?${params}`, token, signal)
    for (const item of page.items) items.set(item.trial.uid, item)
    cursor = page.nextCursor
    if (cursor && cursors.has(cursor)) throw new Error('The evidence API returned a repeated page.')
    if (cursor) cursors.add(cursor)
  } while (cursor)
  return [...items.values()]
}

export function duration(seconds: number | null): string {
  if (seconds === null) return 'Unavailable'
  if (seconds > 0 && seconds < 1) return `${Math.round(seconds * 1000)}ms`
  if (seconds < 60) return `${Number(seconds.toFixed(1))}s`
  if (seconds < 3600) return `${Math.floor(seconds / 60)}m ${Math.floor(seconds % 60)}s`
  if (seconds < 86400) return `${Math.floor(seconds / 3600)}h ${Math.floor(seconds % 3600 / 60)}m`
  return `${Math.floor(seconds / 86400)}d ${Math.floor(seconds % 86400 / 3600)}h`
}

export const utcDate = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium', timeStyle: 'short', timeZone: 'UTC',
})
