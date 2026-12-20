import { useState } from 'react'
import { sessionPost, type BrowserSession } from './session'
import { utcDate } from './evidence'

interface Verification { entries: number; valid: boolean; headHash: string | null }

export function IntegrityCheck({ session }: { session: BrowserSession }) {
  const [pending, setPending] = useState(false)
  const [result, setResult] = useState<(Verification & { checkedAt: Date }) | null>(null)
  const [error, setError] = useState('')

  async function verify() {
    setPending(true)
    setError('')
    setResult(null)
    try {
      const response = await sessionPost('/api/v1/integrity/verify', session)
      if (response.status === 429) throw new Error(`Request limit reached. Retry in ${response.headers.get('Retry-After') ?? 'a few'} seconds.`)
      if (!response.ok) throw new Error(`Verification request returned ${response.status}.`)
      setResult({ ...await response.json() as Verification, checkedAt: new Date() })
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Verification failed.')
    } finally {
      setPending(false)
    }
  }

  return <section className="integrity-panel" aria-labelledby="integrity-heading">
    <div className="integrity-heading">
      <div><h2 id="integrity-heading">Evidence integrity</h2><p>Verify the stored verdict hash chain.</p></div>
      <button className="secondary" onClick={verify} disabled={pending}>{pending ? 'Verifying…' : 'Verify integrity'}</button>
    </div>
    {result && <div role="status" className="integrity-result">
      <strong className={result.valid ? 'passed' : 'failed'}>{result.valid ? 'Chain valid' : 'Chain invalid'}</strong>
      <p>{result.entries} recorded runs · Verified {utcDate.format(result.checkedAt)} UTC</p><code>{result.headHash ?? 'Head unavailable'}</code>
    </div>}
    {error && <p role="alert" className="error-box">{error}</p>}
  </section>
}
