import { useState, type FormEvent } from 'react'
import { useOtpChannel } from './useOtpChannel'
import { api } from '../api/client'
import type { SessionState } from '../api/types'
import { Button, Card, ErrorNote, Field, inputCls } from '../components/ui'
import { useAuth } from './AuthContext'

export function LoginPage() {
  const { auth, login, advance } = useAuth()
  const pendingState = auth.status === 'pending' ? auth.state : null
  return (
    <main className="mx-auto mt-16 max-w-sm p-4">
      <h1 className="mb-1 text-2xl font-semibold">FreshMart Admin</h1>
      <p className="mb-4 text-sm text-slate-500">Staff sign-in</p>
      <Card>
        {pendingState === null && <Credentials onSubmit={login} />}
        {pendingState === 'PENDING_PASSWORD_CHANGE' && <ChangePassword onDone={advance} />}
        {pendingState === 'PENDING_MFA_ENROLL' && <Enrol onDone={advance} />}
        {pendingState === 'PENDING_MFA_VERIFY' && <Verify onDone={advance} />}
      </Card>
    </main>
  )
}

function Credentials({ onSubmit }: { onSubmit: (e: string, p: string) => Promise<SessionState> }) {
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await onSubmit(email.trim(), password) } catch (err) { setError(err) } finally { setBusy(false) }
  }
  return (
    <form onSubmit={go} className="space-y-3">
      <Field label="Email"><input className={inputCls} type="email" autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} required /></Field>
      <Field label="Password"><input className={inputCls} type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required /></Field>
      <ErrorNote error={error} />
      <Button type="submit" disabled={busy || !email || !password} className="w-full">Sign in</Button>
    </form>
  )
}

function Verify({ onDone }: { onDone: (s: SessionState) => Promise<void> }) {
  const { channel, error: sendError, left, resend } = useOtpChannel()
  const [code, setCode] = useState('')
  const [recovery, setRecovery] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const sms = channel.mode === 'sms'
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try {
      const r = await api<{ state: SessionState }>('/api/v1/auth/mfa/verify', { method: 'POST', body: recovery ? { recoveryCode: code.trim() } : { code: code.trim() } })
      await onDone(r.state)
    } catch (err) { setError(err); setBusy(false) }
  }
  if (channel.mode === 'loading') return <p className="text-sm text-slate-600">Sending your code...</p>
  return (
    <form onSubmit={go} className="space-y-3">
      <p className="text-sm text-slate-600">{sms ? (channel.hint ? `We sent a 6-digit code by SMS to ${channel.hint}.` : 'We could not send your code yet.') : 'Enter the code from your authenticator app.'}</p>
      <Field label={recovery ? 'Recovery code' : '6-digit code'}><input className={inputCls} value={code} onChange={(e) => setCode(e.target.value)} inputMode={recovery ? 'text' : 'numeric'} autoComplete="one-time-code" maxLength={recovery ? 16 : 6} /></Field>
      <ErrorNote error={sendError} />
      <ErrorNote error={error} />
      <Button type="submit" disabled={busy || code.trim().length < 6} className="w-full">Verify</Button>
      {sms
        ? <button type="button" className="text-xs text-slate-500 underline disabled:no-underline disabled:opacity-60" disabled={left > 0} onClick={() => void resend()}>{left > 0 ? `Resend code in ${left}s` : 'Send a new code'}</button>
        : <button type="button" className="text-xs text-slate-500 underline" onClick={() => { setRecovery(!recovery); setCode('') }}>{recovery ? 'Use authenticator code' : 'Use a recovery code'}</button>}
    </form>
  )
}

function Enrol({ onDone }: { onDone: (s: SessionState) => Promise<void> }) {
  const [setup, setSetup] = useState<{ secret: string } | null>(null)
  const [codes, setCodes] = useState<string[] | null>(null)
  const [code, setCode] = useState('')
  const [saved, setSaved] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)

  async function start() {
    setBusy(true); setError(null)
    try { setSetup(await api<{ secret: string }>('/api/v1/auth/mfa/enroll/start', { method: 'POST' })) } catch (e) { setError(e) } finally { setBusy(false) }
  }
  async function confirm(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { const r = await api<{ recoveryCodes: string[] }>('/api/v1/auth/mfa/enroll/confirm', { method: 'POST', body: { code: code.trim() } }); setCodes(r.recoveryCodes) }
    catch (err) { setError(err) } finally { setBusy(false) }
  }

  if (codes) {
    return (
      <div className="space-y-3">
        <p className="text-sm font-medium">Save your recovery codes</p>
        <p className="text-sm text-slate-600">Each code works once if you lose your phone. They are shown only now.</p>
        <ul className="grid grid-cols-2 gap-1 rounded bg-slate-100 p-2 font-mono text-sm">{codes.map((c) => <li key={c}>{c}</li>)}</ul>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={saved} onChange={(e) => setSaved(e.target.checked)} /> I have saved these codes somewhere safe</label>
        <Button disabled={!saved} onClick={() => void onDone('ACTIVE')} className="w-full">Continue</Button>
      </div>
    )
  }
  if (!setup) {
    return (
      <div className="space-y-3">
        <p className="text-sm text-slate-600">Your role requires two-step verification. Set up an authenticator app (Google Authenticator, Microsoft Authenticator, Aegis, ...).</p>
        <ErrorNote error={error} />
        <Button onClick={() => void start()} disabled={busy} className="w-full">Start setup</Button>
      </div>
    )
  }
  return (
    <form onSubmit={confirm} className="space-y-3">
      <p className="text-sm text-slate-600">In your authenticator app choose "Enter a setup key" and type this key (time-based):</p>
      <p className="break-all rounded bg-slate-100 p-2 text-center font-mono text-sm tracking-wider" data-testid="totp-secret">{setup.secret}</p>
      <Field label="Then enter the 6-digit code it shows"><input className={inputCls} value={code} onChange={(e) => setCode(e.target.value)} inputMode="numeric" autoComplete="one-time-code" maxLength={6} /></Field>
      <ErrorNote error={error} />
      <Button type="submit" disabled={busy || code.trim().length !== 6} className="w-full">Confirm</Button>
    </form>
  )
}

function ChangePassword({ onDone }: { onDone: (s: SessionState) => Promise<void> }) {
  const [current, setCurrent] = useState('')
  const [next, setNext] = useState('')
  const [again, setAgain] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const mismatch = again !== '' && again !== next
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { const r = await api<{ state: SessionState }>('/api/v1/auth/password', { method: 'POST', body: { currentPassword: current, newPassword: next } }); await onDone(r.state) }
    catch (err) { setError(err); setBusy(false) }
  }
  return (
    <form onSubmit={go} className="space-y-3">
      <p className="text-sm text-slate-600">You must choose a new password before continuing.</p>
      <Field label="Current password"><input className={inputCls} type="password" autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} /></Field>
      <Field label="New password" hint="At least 12 characters; avoid common passwords."><input className={inputCls} type="password" autoComplete="new-password" value={next} onChange={(e) => setNext(e.target.value)} /></Field>
      <Field label="New password again"><input className={inputCls} type="password" autoComplete="new-password" value={again} onChange={(e) => setAgain(e.target.value)} /></Field>
      {mismatch && <p className="text-sm text-red-700">The two new passwords do not match.</p>}
      <ErrorNote error={error} />
      <Button type="submit" disabled={busy || !current || next.length < 12 || mismatch || !again} className="w-full">Change password</Button>
    </form>
  )
}
