import { useEffect, useState, type FormEvent } from 'react'
import { Overview } from './Overview'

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

  function connect(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    window.history.pushState(null, '', '/dashboard')
    setConnected(true)
  }

  function disconnect() {
    window.history.replaceState(null, '', '/')
    setConnected(false)
    setToken('')
  }

  useEffect(() => {
    function navigate() {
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
      {connected ? <Overview token={token} /> : (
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
