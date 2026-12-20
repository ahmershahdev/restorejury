import { useEffect, useState, type FormEvent, type MouseEvent, type ReactNode } from 'react'
import { Overview } from './Overview'
import { RunDetail } from './RunDetail'
import { loadSession, sessionPost, type BrowserSession } from './session'

export function Brand() {
  return (
    <div className="brand">
      <img src="/favicon.svg" alt="" width="36" height="36" />
      RestoreJury
    </div>
  )
}

export function App() {
  const [token, setToken] = useState('')
  const [connected, setConnected] = useState(false)
  const [path, setPath] = useState(() => typeof window === 'undefined' ? '/' : window.location.pathname)
  const [session, setSession] = useState<BrowserSession | null>(null)
  const [sessionError, setSessionError] = useState('')
  const [sessionRevision, setSessionRevision] = useState(0)
  const [signingOut, setSigningOut] = useState(false)
  const signedIn = session?.authenticated === true
  const showDashboard = path !== '/' && (connected || (signedIn && session.role !== null))
  const activeToken = connected ? token : null

  useEffect(() => {
    document.title = path.startsWith('/runs/') ? 'Run evidence | RestoreJury' : path === '/dashboard'
      ? 'Recovery overview | RestoreJury' : 'RestoreJury | Database recovery evidence'
    if (showDashboard) document.getElementById('main')?.focus()
  }, [path, showDashboard])

  useEffect(() => {
    const controller = new AbortController()
    loadSession(controller.signal).then(value => {
      if (!controller.signal.aborted) setSession(value)
    }).catch((failure: unknown) => {
      if (!controller.signal.aborted) setSessionError(failure instanceof Error && !(failure instanceof TypeError) ? failure.message : 'Unable to connect to the evidence service.')
    })
    return () => controller.abort()
  }, [sessionRevision])

  async function signOut() {
    if (!session) return
    setSigningOut(true)
    try {
      const current = await loadSession(new AbortController().signal)
      if (current.authenticated) {
        const response = await sessionPost('/logout', current)
        if (!response.ok) throw new Error('Sign-out failed. Please try again.')
      }
      window.location.replace('/')
    } catch (error) {
      setSessionError(error instanceof Error ? error.message : 'Sign-out failed.')
      setSigningOut(false)
    }
  }

  function connect(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const target = path.startsWith('/runs/') ? path : '/dashboard'
    window.history.pushState(null, '', target)
    setPath(target)
    setConnected(true)
  }

  function disconnect() {
    window.history.replaceState(null, '', '/')
    setPath('/')
    setConnected(false)
    setToken('')
  }

  function navigate(event: MouseEvent<HTMLAnchorElement>, target: string) {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
    event.preventDefault()
    window.history.pushState(null, '', target)
    setPath(target)
    window.scrollTo(0, 0)
  }

  useEffect(() => {
    function navigate() {
      setPath(window.location.pathname)
      if (window.location.pathname === '/') {
        setConnected(false)
        setToken('')
      }
    }
    window.addEventListener('popstate', navigate)
    function restore(event: PageTransitionEvent) {
      if (event.persisted) window.location.reload()
    }
    window.addEventListener('pageshow', restore)
    return () => {
      window.removeEventListener('popstate', navigate)
      window.removeEventListener('pageshow', restore)
    }
  }, [])

  let connectionContent: ReactNode
  if (sessionError) {
    connectionContent = <><p role="alert">{sessionError}</p><button className="secondary" onClick={() => {
      setSessionError(''); setSessionRevision(value => value + 1)
    }}>Retry</button></>
  } else if (!session) {
    connectionContent = <p role="status">Checking sign-in options…</p>
  } else if (!session.oidcEnabled) {
    connectionContent = <TokenForm token={token} setToken={setToken} connect={connect} />
  } else if (!signedIn) {
    connectionContent = <>
      <p>Sign in with your organization’s identity provider to access recovery evidence.</p>
      {new URLSearchParams(window.location.search).get('signin') === 'failed' && <p role="alert">Sign-in failed. Please try again.</p>}
      <a className="primary" href="/oauth2/authorization/restorejury">Sign in <span aria-hidden="true">↗</span></a>
    </>
  } else if (!session.role) {
    connectionContent = <p role="alert">Your identity has no RestoreJury access role. Contact your administrator.</p>
  } else {
    connectionContent = <>
      <p>Your {session.role} session is ready.</p>
      <a className="primary" href="/dashboard" onClick={event => navigate(event, '/dashboard')}>Open dashboard <span aria-hidden="true">↗</span></a>
    </>
  }

  return (
    <div className="shell">
      <a className="skip" href="#main">Skip to content</a>
      <header className={signedIn ? 'topbar signed-in' : 'topbar'}>
        <Brand />
        {signedIn ? <div className="account-actions">
          <span>{session.name}{session.role && ` · ${session.role}`}</span>
          <button className="secondary" disabled={signingOut} onClick={signOut}>Sign out</button>
        </div> : connected && <button className="secondary" onClick={disconnect}>Disconnect</button>}
      </header>
      {sessionError && showDashboard && <p role="alert" className="error-box">{sessionError}</p>}
      {showDashboard ? path.startsWith('/runs/') ? (
        <RunDetail key={path} id={path.slice('/runs/'.length)} token={activeToken} navigate={navigate} />
      ) : <Overview token={activeToken} navigate={navigate} session={session} /> : (
        <main id="main" tabIndex={-1} aria-labelledby="welcome-title" className="welcome">
          <section className="welcome-copy">
            <p className="eyebrow">Database recovery intelligence</p>
            <h1 id="welcome-title">Confidence begins<br />with a restore<span>.</span></h1>
            <p>Verify that your backups recover. See the verdict, data freshness and recovery time for every recorded database.</p>
            <ol className="lifecycle" aria-label="Restore trial lifecycle">
              {['Fetch', 'Restore', 'Check', 'Clean', 'Verdict'].map(phase => <li key={phase}>{phase}</li>)}
            </ol>
          </section>
          <section className="connect-panel" aria-labelledby="connect-title">
            <div className="panel-mark"><img src="/favicon.svg" alt="" width="48" height="48" /></div>
            <h2 id="connect-title">Connect to your evidence</h2>
            {connectionContent}
          </section>
        </main>
      )}
      <footer>RestoreJury <span>·</span> Database recovery evidence</footer>
    </div>
  )
}

export function TokenForm({ token, setToken, connect }: {
  token: string; setToken: (value: string) => void; connect: (event: FormEvent<HTMLFormElement>) => void
}) {
  return <>
    <p>Enter the read token configured for your RestoreJury API. It stays in memory for this browser session.</p>
    <form onSubmit={connect}>
      <label htmlFor="read-token">Read token</label>
      <input id="read-token" type="password" required minLength={32} autoComplete="off"
        placeholder="Paste your read token" value={token} onChange={event => setToken(event.target.value)} />
      <button className="primary" type="submit">Open dashboard <span aria-hidden="true">↗</span></button>
    </form>
  </>
}
