import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import type { Coupon, Redemption } from '../api/types'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label, money, parseAmount } from '../format'

export function CouponsPage() {
  const { data, error, reload } = useLoad((signal) => api<Coupon[]>('/api/v1/admin/coupons', { signal }), [])
  const [adding, setAdding] = useState(false); const [viewing, setViewing] = useState<Coupon | null>(null); const [note, setNote] = useState<unknown>(null)
  async function toggle(c: Coupon) {
    setNote(null)
    try { await api(`/api/v1/admin/coupons/${c.id}/active`, { method: 'POST', body: { active: !c.active } }); void reload(true) } catch (e) { setNote(e) }
  }
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between"><h1 className="text-xl font-semibold">Coupons</h1><Button onClick={() => setAdding(true)}>New coupon</Button></div>
      <p className="text-sm text-slate-600">The server checks every coupon again when an order is placed. Stopping a coupon never changes orders already placed.</p>
      <ErrorNote error={error ?? note} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Code</th><th>Offer</th><th>Valid</th><th className="text-right">Used</th><th className="text-right">Given</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((c) => (
              <tr key={c.id} className="border-t border-slate-100">
                <td className="py-2 font-mono">{c.code} {!c.active && <Badge color="red">stopped</Badge>}</td>
                <td>{c.kind === 'PERCENT' ? `${c.value}% off` : `${money(c.value)} off`}{c.minOrder ? `, min ${money(c.minOrder)}` : ''}{c.maxDiscount ? `, up to ${money(c.maxDiscount)}` : ''}{c.firstOrderOnly ? ', first order' : ''}</td>
                <td className="text-xs">{c.validFrom ? dateTime(c.validFrom) : 'now'} to {c.validTo ? dateTime(c.validTo) : 'no end'}</td>
                <td className="text-right tabular-nums">{c.confirmed}{c.totalLimit ? ` / ${c.totalLimit}` : ''}{c.reserved > 0 && <span className="text-xs text-slate-400"> (+{c.reserved} held)</span>}</td>
                <td className="text-right tabular-nums">{money(c.discountGiven)}</td>
                <td className="space-x-1 text-right"><Button variant="ghost" onClick={() => setViewing(c)}>Uses</Button><Button variant="ghost" onClick={() => void toggle(c)}>{c.active ? 'Stop' : 'Restart'}</Button></td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No coupons yet.</td></tr>}
          </tbody>
        </table>
      </Card>
      {adding && <NewDialog onClose={() => setAdding(false)} onDone={() => { setAdding(false); void reload(true) }} />}
      {viewing && <UsesDialog c={viewing} onClose={() => setViewing(null)} />}
    </div>
  )
}

function iso(local: string): string | null { return local ? new Date(local).toISOString() : null }

function NewDialog({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const [code, setCode] = useState(''); const [desc, setDesc] = useState(''); const [kind, setKind] = useState<'PERCENT' | 'FLAT'>('PERCENT'); const [value, setValue] = useState('')
  const [min, setMin] = useState(''); const [max, setMax] = useState(''); const [from, setFrom] = useState(''); const [to, setTo] = useState('')
  const [total, setTotal] = useState(''); const [per, setPer] = useState('1'); const [first, setFirst] = useState(false)
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const v = parseAmount(value); const minN = min.trim() ? parseAmount(min) : 0; const maxN = max.trim() ? parseAmount(max) : null
  const totalN = total.trim() ? Number(total) : null; const perN = Number(per)
  const ok = /^[A-Z0-9]{3,20}$/.test(code) && v !== null && (kind === 'FLAT' || v <= 90) && minN !== null && (!max.trim() || maxN !== null)
    && (totalN === null || (Number.isInteger(totalN) && totalN > 0)) && Number.isInteger(perN) && perN > 0 && (!from || !to || to > from)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api('/api/v1/admin/coupons', { method: 'POST', sensitive: true, body: { code, description: desc.trim() || null, kind, value: v, minOrder: minN, maxDiscount: maxN, validFrom: iso(from), validTo: iso(to), totalLimit: totalN, perCustomerLimit: perN, firstOrderOnly: first } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="New coupon" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <div className="grid grid-cols-2 gap-2">
          <Field label="Code" hint="Capital letters and digits, 3-20."><input className={inputCls} value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} maxLength={20} /></Field>
          <Field label="Type"><select className={inputCls} value={kind} onChange={(e) => setKind(e.target.value as 'PERCENT' | 'FLAT')}><option value="PERCENT">Percent off</option><option value="FLAT">Rupees off</option></select></Field>
        </div>
        <Field label="Short description (optional)"><input className={inputCls} maxLength={200} value={desc} onChange={(e) => setDesc(e.target.value)} /></Field>
        <div className="grid grid-cols-3 gap-2">
          <Field label={kind === 'PERCENT' ? 'Percent (max 90)' : 'Amount (₹)'}><input className={inputCls} inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} /></Field>
          <Field label="Minimum order (₹)"><input className={inputCls} inputMode="decimal" value={min} onChange={(e) => setMin(e.target.value)} /></Field>
          <Field label="Discount cap (₹)"><input className={inputCls} inputMode="decimal" value={max} onChange={(e) => setMax(e.target.value)} /></Field>
        </div>
        <div className="grid grid-cols-2 gap-2">
          <Field label="Starts (optional)"><input type="datetime-local" className={inputCls} value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
          <Field label="Ends (optional)"><input type="datetime-local" className={inputCls} value={to} onChange={(e) => setTo(e.target.value)} /></Field>
        </div>
        <div className="grid grid-cols-2 gap-2">
          <Field label="Total uses allowed (blank = unlimited)"><input className={inputCls} inputMode="numeric" value={total} onChange={(e) => setTotal(e.target.value)} /></Field>
          <Field label="Uses per customer"><input className={inputCls} inputMode="numeric" value={per} onChange={(e) => setPer(e.target.value)} /></Field>
        </div>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={first} onChange={(e) => setFirst(e.target.checked)} /> First order only</label>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || !ok}>Create coupon</Button></div>
      </form>
    </Modal>
  )
}

function UsesDialog({ c, onClose }: { c: Coupon; onClose: () => void }) {
  const { data, error } = useLoad((signal) => api<Redemption[]>(`/api/v1/admin/coupons/${c.id}/redemptions`, { signal }), [c.id])
  return (
    <Modal title={`Uses of ${c.code}`} onClose={onClose}>
      <ErrorNote error={error} />
      <table className="w-full text-left text-sm"><tbody>
        {(data ?? []).map((r) => <tr key={r.orderNo + r.at} className="border-t border-slate-100"><td className="py-1">{r.orderNo}</td><td>{label(r.status)}</td><td className="text-right tabular-nums">{money(r.amount)}</td><td className="text-right text-xs">{dateTime(r.at)}</td></tr>)}
        {data?.length === 0 && <tr><td className="py-4 text-center text-slate-500">Not used yet.</td></tr>}
      </tbody></table>
      <div className="mt-3 flex justify-end"><Button variant="ghost" onClick={onClose}>Close</Button></div>
    </Modal>
  )
}
