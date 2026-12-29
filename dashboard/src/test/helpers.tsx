import { render } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import type { ReactElement } from 'react'
import { vi } from 'vitest'
import { AuthProvider, useAuth } from '../auth/AuthContext'
import type { Me } from '../api/types'

export type Call = { method: string; path: string; body: unknown; headers: Record<string, string> }
type Reply = { status?: number; body?: unknown } | ((call: Call) => { status?: number; body?: unknown })

/** A fake backend: `routes` maps "METHOD /path" (query string ignored) to a reply. Unknown routes fail the test loudly. */
export function fakeBackend(routes: Record<string, Reply>) {
  const calls: Call[] = []
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input), 'http://localhost')
    const call: Call = { method: init?.method ?? 'GET', path: url.pathname, body: init?.body ? JSON.parse(String(init.body)) : undefined, headers: (init?.headers ?? {}) as Record<string, string> }
    calls.push(call)
    const key = `${call.method} ${call.path}`
    const r = routes[key]
    if (!r) throw new Error('Unexpected request: ' + key)
    const out = typeof r === 'function' ? r(call) : r
    const status = out.status ?? 200
    return new Response(status === 204 || out.body === undefined ? null : JSON.stringify(out.body), { status, headers: { 'Content-Type': 'application/json' } })
  })
  vi.stubGlobal('fetch', fn)
  return { calls, fn, last: (method: string, path: string) => [...calls].reverse().find((c) => c.method === method && c.path === path) }
}

export const me = (permissions: string[], extra: Partial<Me> = {}): Me => ({
  userId: 'u1', email: 'staff@example.test', displayName: 'Staff', roles: ['MANAGER'], permissions, mfaVerifiedAt: new Date().toISOString(), ...extra,
})

function Gate({ children }: { children: ReactElement }) {
  const { auth } = useAuth()
  return auth.status === 'active' ? children : <p>signing in</p>
}

/** Renders a page inside the real AuthProvider, signed in as someone with `permissions`, against a fake backend. */
export function renderPage(ui: ReactElement, opts: { permissions: string[]; routes?: Record<string, Reply>; path?: string; route?: string }) {
  const backend = fakeBackend({ 'GET /api/v1/auth/me': { body: me(opts.permissions) }, ...opts.routes })
  const view = render(
    <MemoryRouter initialEntries={[opts.path ?? '/']}>
      <AuthProvider><Routes><Route path={opts.route ?? '/'} element={<Gate>{ui}</Gate>} /></Routes></AuthProvider>
    </MemoryRouter>,
  )
  return { ...view, backend }
}

export const problem = (status: number, code: string, detail: string) => ({ status, body: { code, detail, status } })
