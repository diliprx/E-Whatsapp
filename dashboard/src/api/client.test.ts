import { beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError, qs, setStepUpHandler, setUnauthenticatedHandler } from './client'
import { fakeBackend, problem } from '../test/helpers'

beforeEach(() => { document.cookie = 'XSRF-TOKEN=tok-123'; setStepUpHandler(null); setUnauthenticatedHandler(() => {}) })

describe('api client', () => {
  it('sends no CSRF header on reads and always uses same-origin credentials', async () => {
    const b = fakeBackend({ 'GET /api/v1/x': { body: { ok: 1 } } })
    expect(await api('/api/v1/x')).toEqual({ ok: 1 })
    expect(b.calls[0]?.headers['X-XSRF-TOKEN']).toBeUndefined()
    expect((b.fn.mock.calls[0]?.[1] as RequestInit).credentials).toBe('same-origin')
  })

  it('echoes the XSRF cookie on every state-changing call', async () => {
    const b = fakeBackend({ 'POST /api/v1/x': { status: 204 }, 'PUT /api/v1/y': { status: 204 }, 'DELETE /api/v1/z': { status: 204 } })
    await api('/api/v1/x', { method: 'POST', body: { a: 1 } })
    await api('/api/v1/y', { method: 'PUT', body: {} })
    await api('/api/v1/z', { method: 'DELETE' })
    for (const c of b.calls) expect(c.headers['X-XSRF-TOKEN']).toBe('tok-123')
  })

  it('fetches a CSRF token first when the cookie is missing', async () => {
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'
    const b = fakeBackend({ 'GET /api/v1/auth/csrf': { body: { headerName: 'X-XSRF-TOKEN', token: 'fresh' } }, 'POST /api/v1/x': { status: 204 } })
    await api('/api/v1/x', { method: 'POST', body: {} })
    expect(b.calls.map((c) => c.path)).toEqual(['/api/v1/auth/csrf', '/api/v1/x'])
    expect(b.calls[1]?.headers['X-XSRF-TOKEN']).toBe('fresh')
  })

  it('never reuses an old token after the server clears the cookie (regression found against the real backend)', async () => {
    // Spring clears XSRF-TOKEN after authentication changes. The next write must fetch a NEW token, not replay the remembered one.
    let step = 0
    const b = fakeBackend({
      'POST /api/v1/first': () => { document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'; step++; return { status: 204 } },
      'GET /api/v1/auth/csrf': () => { document.cookie = 'XSRF-TOKEN=rotated-456'; return { body: { headerName: 'X-XSRF-TOKEN', token: 'rotated-456' } } },
      'POST /api/v1/second': { status: 204 },
    })
    await api('/api/v1/first', { method: 'POST', body: {} })
    await api('/api/v1/second', { method: 'POST', body: {} })
    expect(step).toBe(1)
    expect(b.calls.map((c) => c.path)).toEqual(['/api/v1/first', '/api/v1/auth/csrf', '/api/v1/second'])
    expect(b.calls[2]?.headers['X-XSRF-TOKEN']).toBe('rotated-456')
  })

  it('turns problem documents into ApiError with the stable code', async () => {
    fakeBackend({ 'GET /api/v1/x': problem(409, 'LARGE_PRICE_CHANGE', 'check it') })
    await expect(api('/api/v1/x')).rejects.toMatchObject({ status: 409, code: 'LARGE_PRICE_CHANGE', message: 'check it' })
    fakeBackend({ 'GET /api/v1/x': { status: 500, body: undefined } })
    await expect(api('/api/v1/x')).rejects.toBeInstanceOf(ApiError)
  })

  it('reports a lost session on 401', async () => {
    const gone = vi.fn()
    setUnauthenticatedHandler(gone)
    fakeBackend({ 'GET /api/v1/x': problem(401, 'UNAUTHENTICATED', 'no') })
    await expect(api('/api/v1/x')).rejects.toMatchObject({ status: 401 })
    expect(gone).toHaveBeenCalledOnce()
  })

  it('asks for a fresh MFA code on a refused sensitive action and retries exactly once', async () => {
    let n = 0
    const b = fakeBackend({ 'POST /api/v1/pay': () => (++n === 1 ? problem(403, 'FORBIDDEN', 'Access denied') : { body: { done: true } }) })
    const step = vi.fn(async () => true)
    setStepUpHandler(step)
    expect(await api('/api/v1/pay', { method: 'POST', body: {}, sensitive: true })).toEqual({ done: true })
    expect(step).toHaveBeenCalledOnce()
    expect(b.calls).toHaveLength(2)
  })

  it('does not retry when the user cancels the MFA prompt, nor loop when still refused', async () => {
    fakeBackend({ 'POST /api/v1/pay': problem(403, 'FORBIDDEN', 'Access denied') })
    setStepUpHandler(async () => false)
    await expect(api('/api/v1/pay', { method: 'POST', body: {}, sensitive: true })).rejects.toMatchObject({ status: 403 })
    const step = vi.fn(async () => true)
    setStepUpHandler(step)
    const b = fakeBackend({ 'POST /api/v1/pay': problem(403, 'FORBIDDEN', 'Access denied') })
    await expect(api('/api/v1/pay', { method: 'POST', body: {}, sensitive: true })).rejects.toMatchObject({ status: 403 })
    expect(step).toHaveBeenCalledOnce()                 // a user who simply lacks the permission is prompted once, then told no
    expect(b.calls).toHaveLength(2)
  })

  it('never prompts for non-sensitive calls', async () => {
    const step = vi.fn(async () => true)
    setStepUpHandler(step)
    fakeBackend({ 'GET /api/v1/x': problem(403, 'FORBIDDEN', 'Access denied') })
    await expect(api('/api/v1/x')).rejects.toMatchObject({ status: 403 })
    expect(step).not.toHaveBeenCalled()
  })

  it('builds query strings from defined values only', () => {
    expect(qs({ a: 1, b: '', c: undefined, d: null, e: false, f: 'x y' })).toBe('?a=1&e=false&f=x+y')
    expect(qs({})).toBe('')
  })
})
