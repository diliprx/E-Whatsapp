import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import { Button, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useOtpChannel } from './useOtpChannel'

/** Shown when a sensitive action needs a recent check. Sends a fresh SMS code (or asks for the authenticator code). Resolves true only when the server accepted it. */
export function StepUpDialog({ onDone }: { onDone: (ok: boolean) => void }) {
  const { channel, error: sendError, left, resend } = useOtpChannel()
  const [code, setCode] = useState('')
  const [recovery, setRecovery] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const sms = channel.mode === 'sms'

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true); setError(null)
    try {
      await api('/api/v1/auth/mfa/verify', { method: 'POST', body: recovery ? { recoveryCode: code.trim() } : { code: code.trim() } })
      onDone(true)
    } catch (err) { setError(err); setBusy(false) }
  }

  return (
    <Modal title="Confirm it's you" onClose={() => onDone(false)}>
      <form onSubmit={submit} className="space-y-3">
        <p className="text-sm text-slate-600">
          {channel.mode === 'loading' ? 'Sending your code...' : sms ? (channel.hint ? `This action needs a fresh code. We sent one by SMS to ${channel.hint}.` : 'This action needs a fresh code, but it could not be sent yet.') : 'This action needs a fresh code from your authenticator app.'}
        </p>
        <Field label={recovery ? 'Recovery code' : '6-digit code'}>
          <input className={inputCls} value={code} onChange={(e) => setCode(e.target.value)} inputMode={recovery ? 'text' : 'numeric'} autoComplete="one-time-code" maxLength={recovery ? 16 : 6} />
        </Field>
        <ErrorNote error={sendError} />
        <ErrorNote error={error} />
        <div className="flex items-center justify-between">
          {sms
            ? <button type="button" className="text-xs text-slate-500 underline disabled:no-underline disabled:opacity-60" disabled={left > 0} onClick={() => void resend()}>{left > 0 ? `Resend code in ${left}s` : 'Send a new code'}</button>
            : <button type="button" className="text-xs text-slate-500 underline" onClick={() => { setRecovery(!recovery); setCode('') }}>{recovery ? 'Use authenticator code' : 'Use a recovery code'}</button>}
          <div className="flex gap-2">
            <Button variant="ghost" onClick={() => onDone(false)}>Cancel</Button>
            <Button type="submit" disabled={busy || code.trim().length < 6}>Confirm</Button>
          </div>
        </div>
      </form>
    </Modal>
  )
}
