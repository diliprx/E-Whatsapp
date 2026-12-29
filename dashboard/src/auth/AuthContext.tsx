import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { api, ApiError, setStepUpHandler, setUnauthenticatedHandler } from '../api/client'
import type { Me, SessionState } from '../api/types'
import { StepUpDialog } from './StepUpDialog'

export type Auth =
  | { status: 'loading' }
  | { status: 'anonymous' }
  | { status: 'pending'; state: Exclude<SessionState, 'ACTIVE'> }
  | { status: 'active'; me: Me }

type Ctx = {
  auth: Auth
  /** Sign in with email + password. Resolves to the next required step. */
  login: (email: string, password: string) => Promise<SessionState>
  refresh: () => Promise<void>
  advance: (state: SessionState) => Promise<void>
  logout: () => Promise<void>
}

const AuthCtx = createContext<Ctx | null>(null)
export const useAuth = () => { const c = useContext(AuthCtx); if (!c) throw new Error('AuthProvider missing'); return c }
export function useMe(): Me { const a = useAuth().auth; if (a.status !== 'active') throw new Error('Not signed in'); return a.me }

export function AuthProvider({ children }: { children: ReactNode }) {
  const [auth, setAuth] = useState<Auth>({ status: 'loading' })
  const [stepUpOpen, setStepUpOpen] = useState(false)
  const resolver = useRef<((ok: boolean) => void) | null>(null)

  const refresh = useCallback(async () => {
    try { setAuth({ status: 'active', me: await api<Me>('/api/v1/auth/me') }) }
    catch { setAuth({ status: 'anonymous' }) }              // no session, or a half-finished sign-in: start again from the login screen
  }, [])

  useEffect(() => { void refresh() }, [refresh])

  useEffect(() => {
    setUnauthenticatedHandler(() => { setAuth((a) => (a.status === 'active' ? { status: 'anonymous' } : a)) })
    setStepUpHandler(() => new Promise<boolean>((resolve) => { resolver.current = resolve; setStepUpOpen(true) }))
    return () => setStepUpHandler(null)
  }, [])

  const login = useCallback(async (email: string, password: string) => {
    const r = await api<{ state: SessionState }>('/api/v1/auth/login', { method: 'POST', body: { email, password } })
    if (r.state === 'ACTIVE') await refresh(); else setAuth({ status: 'pending', state: r.state })
    return r.state
  }, [refresh])

  const advance = useCallback(async (state: SessionState) => {
    if (state === 'ACTIVE') await refresh(); else setAuth({ status: 'pending', state })
  }, [refresh])

  const logout = useCallback(async () => {
    try { await api('/api/v1/auth/logout', { method: 'POST' }) } catch (e) { if (!(e instanceof ApiError)) throw e }
    setAuth({ status: 'anonymous' })
  }, [])

  const finishStepUp = async (ok: boolean) => { setStepUpOpen(false); if (ok) await refresh(); resolver.current?.(ok); resolver.current = null }

  const value = useMemo(() => ({ auth, login, refresh, advance, logout }), [auth, login, refresh, advance, logout])
  return (
    <AuthCtx.Provider value={value}>
      {children}
      {stepUpOpen && <StepUpDialog onDone={finishStepUp} />}
    </AuthCtx.Provider>
  )
}
