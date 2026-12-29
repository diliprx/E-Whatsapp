// The ONLY place the dashboard talks to the backend.
//  - same-origin requests with the HttpOnly session cookie (credentials are never readable by scripts; nothing is stored in localStorage/sessionStorage)
//  - CSRF: the backend issues an XSRF-TOKEN cookie (and clears/rotates it after authentication changes); every state-changing call echoes the CURRENT one in X-XSRF-TOKEN
//  - errors arrive as RFC 7807 problem documents with a stable `code`
//  - 401 -> the session is gone (sign in again); a refused sensitive action -> ask for a fresh MFA code, then retry once

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public requestId?: string) { super(message) }
}

type Problem = { code?: string; detail?: string; requestId?: string }

let onUnauthenticated: () => void = () => {}
let stepUp: (() => Promise<boolean>) | null = null

export function setUnauthenticatedHandler(fn: () => void) { onUnauthenticated = fn }
/** The app registers a function that shows the MFA dialog and resolves true once a fresh code was accepted. */
export function setStepUpHandler(fn: (() => Promise<boolean>) | null) { stepUp = fn }

function cookie(name: string): string | null {
  const m = document.cookie.split('; ').find((c) => c.startsWith(name + '='))
  return m ? decodeURIComponent(m.slice(name.length + 1)) : null
}

/** The XSRF-TOKEN cookie is the single source of truth. The server clears or rotates it after sign-in / MFA / password changes, so a remembered
 *  copy would go stale and be refused: when the cookie is absent, ask the server for a fresh one every time. */
async function ensureCsrf(): Promise<string> {
  const fromCookie = cookie('XSRF-TOKEN')
  if (fromCookie) return fromCookie
  const r = await fetch('/api/v1/auth/csrf', { credentials: 'same-origin', headers: { Accept: 'application/json' } })
  if (!r.ok) throw new ApiError(r.status, 'CSRF_UNAVAILABLE', 'Could not start a secure session')
  const body = (await r.json()) as { token: string }
  return cookie('XSRF-TOKEN') ?? body.token
}

export type Options = { method?: 'GET' | 'POST' | 'PUT' | 'DELETE'; body?: unknown; sensitive?: boolean; signal?: AbortSignal }

export async function api<T = unknown>(path: string, opts: Options = {}): Promise<T> {
  const method = opts.method ?? 'GET'
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (method !== 'GET') {
    headers['X-XSRF-TOKEN'] = await ensureCsrf()
    if (opts.body !== undefined) headers['Content-Type'] = 'application/json'
  }
  const res = await fetch(path, { method, headers, credentials: 'same-origin', signal: opts.signal, body: opts.body === undefined ? undefined : JSON.stringify(opts.body) })
  if (res.status === 204) return undefined as T
  const text = await res.text()
  const data: unknown = text ? safeJson(text) : undefined
  if (res.ok) return data as T
  const p = (data ?? {}) as Problem
  if (res.status === 401) onUnauthenticated()
  if (res.status === 403 && opts.sensitive && stepUp && (await stepUp())) return api<T>(path, { ...opts, sensitive: false })   // retried once, after a fresh MFA code
  throw new ApiError(res.status, p.code ?? 'ERROR', p.detail ?? 'Something went wrong', p.requestId)
}

function safeJson(t: string): unknown { try { return JSON.parse(t) } catch { return undefined } }

/** Query string from defined values only. */
export function qs(params: Record<string, string | number | boolean | undefined | null>): string {
  const u = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== '') u.set(k, String(v))
  const s = u.toString()
  return s ? '?' + s : ''
}
