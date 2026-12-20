import { useEffect, useState, type FormEvent, type MouseEvent } from 'react'
import { Overview } from './Overview'
import { RunDetail } from './RunDetail'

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
    return () => window.removeEventListener('popstate', navigate)
  }, [])

  return (
    <div className="shell">
      <a className="skip" href="#main">Skip to content</a>
      <header className="topbar">
        <Brand />
        {connected && <button className="secondary" onClick={disconnect}>Disconnect</button>}
      </header>
      {connected ? path.startsWith('/runs/') ? (
        <RunDetail key={path} id={path.slice('/runs/'.length)} token={token} navigate={navigate} />
      ) : <Overview token={token} navigate={navigate} /> : (
        <main id="main" className="welcome">
          <section className="welcome-copy">
            <p className="eyebrow">Database recovery intelligence</p>
            <h1>Confidence begins<br />with a restore<span>.</span></h1>
            <p>Verify that your backups recover. See the verdict, data freshness and recovery time for every recorded database.</p>
            <ol className="lifecycle" aria-label="Restore trial lifecycle">
              {['Fetch', 'Restore', 'Check', 'Clean', 'Verdict'].map(phase => <li key={phase}>{phase}</li>)}
            </ol>
          </section>
          <section className="connect-panel" aria-labelledby="connect-title">
            <div className="panel-mark"><img src="/favicon.svg" alt="" width="48" height="48" /></div>
            <h2 id="connect-title">Connect to your evidence</h2>
            <p>Enter the read token configured for your RestoreJury API. It stays in memory for this browser session.</p>
            <form onSubmit={connect}>
              <label htmlFor="read-token">Read token</label>
              <input id="read-token" type="password" required minLength={32} autoComplete="off"
                placeholder="Paste your read token" value={token}
                onChange={event => setToken(event.target.value)} />
              <button className="primary" type="submit">Open dashboard <span aria-hidden="true">↗</span></button>
            </form>
          </section>
        </main>
      )}
      <footer>RestoreJury <span>·</span> Database recovery evidence</footer>
    </div>
  )
}
