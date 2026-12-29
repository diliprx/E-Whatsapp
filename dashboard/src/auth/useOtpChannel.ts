import { useCallback, useEffect, useRef, useState } from 'react'
import { api, ApiError } from '../api/client'

export type OtpChannel =
  | { mode: 'loading' }
  | { mode: 'app' }                                  // the shop uses authenticator-app codes
  | { mode: 'sms'; hint: string }                    // a code was sent by SMS to the phone the owner registered (shown masked)

/**
 * Asks the server to send the sign-in code. The destination is never chosen here: the server uses the phone registered for the account and returns it masked.
 * If the shop has SMS codes switched off the server says so and the screens fall back to the authenticator-app wording.
 */
export function useOtpChannel() {
  const [channel, setChannel] = useState<OtpChannel>({ mode: 'loading' })
  const [error, setError] = useState<unknown>(null)
  const [left, setLeft] = useState(0)
  const started = useRef(false)

  const send = useCallback(async () => {
    setError(null)
    try {
      const r = await api<{ phoneHint: string; resendInSeconds: number }>('/api/v1/auth/otp/send', { method: 'POST' })
      setChannel({ mode: 'sms', hint: r.phoneHint })
      setLeft(Math.max(0, Math.min(r.resendInSeconds, 120)))
    } catch (e) {
      if (e instanceof ApiError && e.code === 'SMS_NOT_ENABLED') { setChannel({ mode: 'app' }); return }
      setError(e)
      setChannel((c) => (c.mode === 'loading' ? { mode: 'sms', hint: '' } : c))
      if (e instanceof ApiError && e.status === 429) setLeft(0)
    }
  }, [])

  useEffect(() => { if (!started.current) { started.current = true; void send() } }, [send])
  useEffect(() => {
    if (left <= 0) return
    const t = setTimeout(() => setLeft((l) => l - 1), 1000)
    return () => clearTimeout(t)
  }, [left])

  return { channel, error, left, resend: send }
}
