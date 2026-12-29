import { useEffect, useRef, type ButtonHTMLAttributes, type ReactNode } from 'react'
import { ApiError } from '../api/client'

const tone = {
  gray: 'bg-slate-100 text-slate-700', green: 'bg-emerald-100 text-emerald-800', amber: 'bg-amber-100 text-amber-800',
  red: 'bg-red-100 text-red-800', blue: 'bg-sky-100 text-sky-800',
} as const
export function Badge({ children, color = 'gray' }: { children: ReactNode; color?: keyof typeof tone }) {
  return <span className={`inline-block rounded-full px-2 py-0.5 text-xs font-medium ${tone[color]}`}>{children}</span>
}

type BtnProps = ButtonHTMLAttributes<HTMLButtonElement> & { variant?: 'primary' | 'danger' | 'ghost' }
export function Button({ variant = 'primary', className = '', ...p }: BtnProps) {
  const v = { primary: 'bg-emerald-700 text-white hover:bg-emerald-800', danger: 'bg-red-700 text-white hover:bg-red-800', ghost: 'border border-slate-300 bg-white hover:bg-slate-100' }[variant]
  return <button type="button" {...p} className={`rounded px-3 py-1.5 text-sm font-medium disabled:cursor-not-allowed disabled:opacity-50 ${v} ${className}`} />
}

export function Card({ title, children, actions }: { title?: string; children: ReactNode; actions?: ReactNode }) {
  return (
    <section className="rounded-lg border border-slate-200 bg-white p-4 shadow-sm">
      {(title || actions) && <div className="mb-3 flex items-center justify-between"><h2 className="text-base font-semibold">{title}</h2>{actions}</div>}
      {children}
    </section>
  )
}

export function ErrorNote({ error }: { error: unknown }) {
  if (!error) return null
  const e = error instanceof ApiError ? error : null
  return (
    <div role="alert" className="rounded border border-red-200 bg-red-50 p-3 text-sm text-red-800">
      {e ? e.message : 'Something went wrong. Please try again.'}
      {e?.requestId && <span className="ml-2 text-xs text-red-600">(ref {e.requestId})</span>}
    </div>
  )
}

export function Field({ label, children, hint }: { label: string; children: ReactNode; hint?: string }) {
  return (
    <label className="block text-sm">
      <span className="mb-1 block font-medium">{label}</span>
      {children}
      {hint && <span className="mt-1 block text-xs text-slate-500">{hint}</span>}
    </label>
  )
}
export const inputCls = 'w-full rounded border border-slate-300 px-2 py-1.5 text-sm focus:border-emerald-600 focus:outline-none focus:ring-1 focus:ring-emerald-600'

/** Accessible modal: labelled, closes on Escape, keeps focus inside, returns focus afterwards. */
export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const prev = document.activeElement as HTMLElement | null
    const first = box.current?.querySelector<HTMLElement>('input,textarea,select,button')
    first?.focus()
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') { e.stopPropagation(); onClose(); return }
      if (e.key !== 'Tab' || !box.current) return
      const f = [...box.current.querySelectorAll<HTMLElement>('input,textarea,select,button,a[href]')].filter((x) => !x.hasAttribute('disabled'))
      const a = f[0], z = f[f.length - 1]
      if (!a || !z) return
      if (e.shiftKey && document.activeElement === a) { e.preventDefault(); z.focus() }
      else if (!e.shiftKey && document.activeElement === z) { e.preventDefault(); a.focus() }
    }
    document.addEventListener('keydown', onKey)
    return () => { document.removeEventListener('keydown', onKey); prev?.focus() }
  }, [onClose])
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4">
      <div ref={box} role="dialog" aria-modal="true" aria-label={title} className="w-full max-w-md rounded-lg bg-white p-5 shadow-xl">
        <h2 className="mb-3 text-lg font-semibold">{title}</h2>
        {children}
      </div>
    </div>
  )
}

export function Pager({ page, onPage, hasMore }: { page: number; onPage: (p: number) => void; hasMore: boolean }) {
  return (
    <div className="mt-3 flex items-center justify-end gap-2 text-sm">
      <Button variant="ghost" disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</Button>
      <span>Page {page + 1}</span>
      <Button variant="ghost" disabled={!hasMore} onClick={() => onPage(page + 1)}>Next</Button>
    </div>
  )
}
