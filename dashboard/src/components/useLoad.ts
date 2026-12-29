import { useCallback, useEffect, useRef, useState } from 'react'

/** Loads data, exposes error/loading, reloads on demand and (optionally) on a timer. Stale responses are ignored. */
export function useLoad<T>(fn: (signal: AbortSignal) => Promise<T>, deps: unknown[], everyMs?: number) {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<unknown>(null)
  const [loading, setLoading] = useState(true)
  const seq = useRef(0)
  const fnRef = useRef(fn)
  fnRef.current = fn

  const reload = useCallback(async (quiet = false) => {
    const mine = ++seq.current
    const ctl = new AbortController()
    if (!quiet) setLoading(true)
    try { const d = await fnRef.current(ctl.signal); if (mine === seq.current) { setData(d); setError(null) } }
    catch (e) { if (mine === seq.current) setError(e) }
    finally { if (mine === seq.current) setLoading(false) }
  }, [])

  useEffect(() => { void reload() // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps)
  useEffect(() => {
    if (!everyMs) return
    const t = setInterval(() => void reload(true), everyMs)
    return () => clearInterval(t)
  }, [everyMs, reload])
  return { data, error, loading, reload }
}
