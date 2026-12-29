const inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 })
export const money = (n: number | null | undefined) => (n === null || n === undefined ? '-' : inr.format(n))

const dt = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' })
export const dateTime = (iso: string | null | undefined) => (iso ? dt.format(new Date(iso)) : '-')

export function ago(iso: string | null | undefined, now: number = Date.now()): string {
  if (!iso) return '-'
  const s = Math.max(0, Math.round((now - new Date(iso).getTime()) / 1000))
  if (s < 60) return 'just now'
  if (s < 3600) return `${Math.floor(s / 60)} min ago`
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`
  return `${Math.floor(s / 86400)} d ago`
}

export const label = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase())

/** Stock quantities are held in base units (g, ml, pieces); show them the way a shopkeeper reads them. */
export function qty(n: number, unitType: string): string {
  const v = (x: number) => String(Math.round(x * 1000) / 1000)
  if (unitType === 'WEIGHT') return n >= 1000 ? `${v(n / 1000)} kg` : `${v(n)} g`
  if (unitType === 'VOLUME') return n >= 1000 ? `${v(n / 1000)} l` : `${v(n)} ml`
  return `${v(n)} pcs`
}

/** A money amount typed by a person: up to 2 decimals, positive. Returns null when it is not one. */
export function parseAmount(s: string): number | null {
  const t = s.trim()
  if (!/^\d{1,9}(\.\d{1,2})?$/.test(t)) return null
  const n = Number(t)
  return n > 0 ? n : null
}

/** Today in the shop's time zone as yyyy-mm-dd (what a date input and the reports API use). */
export function today(now: Date = new Date()): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now)
}
export const monthStart = (now: Date = new Date()) => today(now).slice(0, 8) + '01'
