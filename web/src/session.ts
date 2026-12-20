export interface BrowserSession {
  oidcEnabled: boolean
  authenticated: boolean
  name: string | null
  role: 'viewer' | 'operator' | null
  csrfToken: string | null
  csrfHeader: string | null
}

export async function loadSession(signal: AbortSignal): Promise<BrowserSession> {
  const response = await fetch('/session', { cache: 'no-store', credentials: 'same-origin', signal })
  if (response.status === 429) throw new Error('Request limit reached. Please retry shortly.')
  if (!response.ok) throw new Error('Unable to load sign-in options.')
  return response.json() as Promise<BrowserSession>
}

export function sessionPost(path: string, session: BrowserSession): Promise<Response> {
  if (!session.authenticated || !session.csrfHeader || !session.csrfToken) {
    return Promise.reject(new Error('Your session has expired. Please sign in again.'))
  }
  return fetch(path, {
    method: 'POST', credentials: 'same-origin', cache: 'no-store',
    headers: { [session.csrfHeader]: session.csrfToken, Accept: 'application/json' },
  })
}
