import { useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { Product, Purchase, Supplier } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label, money, parseAmount, today } from '../format'

const UNITS: Record<string, string[]> = { WEIGHT: ['kg', 'g'], VOLUME: ['l', 'ml'], COUNT: ['piece', 'pack', 'bundle'] }
const SIZE = 25

export function PurchasesPage() {
  const me = useMe()
  const [tab, setTab] = useState<'purchases' | 'suppliers'>('purchases')
  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Purchases and suppliers</h1>
      <div className="flex gap-2">
        <Button variant={tab === 'purchases' ? 'primary' : 'ghost'} onClick={() => setTab('purchases')}>Purchases</Button>
        {can(me, 'SUPPLIER_MANAGE') && <Button variant={tab === 'suppliers' ? 'primary' : 'ghost'} onClick={() => setTab('suppliers')}>Suppliers</Button>}
      </div>
      {tab === 'purchases' ? <Purchases /> : <Suppliers />}
    </div>
  )
}

function Purchases() {
  const me = useMe()
  const [page, setPage] = useState(0)
  const { data, error, reload } = useLoad((signal) => api<Purchase[]>('/api/v1/admin/purchases' + qs({ page, size: SIZE }), { signal }), [page])
  const [adding, setAdding] = useState(false); const [voiding, setVoiding] = useState<Purchase | null>(null)
  const record = can(me, 'SUPPLIER_MANAGE') && can(me, 'INVENTORY_ADJUST')
  return (
    <>
      <div className="flex justify-end">{record && <Button onClick={() => setAdding(true)}>Record purchase</Button>}</div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Date</th><th>Type</th><th>Invoice</th><th>Paid from</th><th className="text-right">Total</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((p) => (
              <tr key={p.id} className={`border-t border-slate-100 ${p.voided ? 'text-slate-400 line-through' : ''}`}>
                <td className="py-2">{p.purchaseDate}</td><td>{p.type === 'OPENING_STOCK' ? 'Opening stock' : 'Purchase'}</td><td>{p.invoiceNo ?? '-'}</td><td>{p.paidVia ? label(p.paidVia) : 'Owner capital'}</td>
                <td className="text-right tabular-nums">{money(p.total)}</td>
                <td className="text-right">{p.voided ? <Badge>cancelled</Badge> : can(me, 'EXPENSE_CORRECT') && <Button variant="ghost" onClick={() => setVoiding(p)}>Cancel...</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No purchases yet.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {adding && <PurchaseDialog onClose={() => setAdding(false)} onDone={() => { setAdding(false); void reload(true) }} />}
      {voiding && <VoidDialog purchase={voiding} onClose={() => setVoiding(null)} onDone={() => { setVoiding(null); void reload(true) }} />}
    </>
  )
}

type Line = { productId: string; quantity: string; unit: string; cost: string }

function PurchaseDialog({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const products = useLoad((signal) => api<Product[]>('/api/v1/admin/catalogue/products?size=100', { signal }), [])
  const suppliers = useLoad((signal) => api<Supplier[]>('/api/v1/admin/suppliers?size=100', { signal }), [])
  const [type, setType] = useState<'PURCHASE' | 'OPENING_STOCK'>('PURCHASE')
  const [supplierId, setSupplierId] = useState(''); const [paidVia, setPaidVia] = useState('CASH'); const [invoice, setInvoice] = useState(''); const [date, setDate] = useState(today())
  const [lines, setLines] = useState<Line[]>([{ productId: '', quantity: '', unit: 'kg', cost: '' }])
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const prods = products.data ?? []
  const set = (i: number, patch: Partial<Line>) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, ...patch } : l)))
  const parsed = lines.map((l) => ({ l, q: /^\d{1,10}(\.\d{1,3})?$/.test(l.quantity.trim()) && Number(l.quantity) > 0 ? Number(l.quantity) : null, c: parseAmount(l.cost) }))
  const total = parsed.reduce((s, x) => s + (x.c ?? 0), 0)
  const ok = parsed.every((x) => x.l.productId && x.q !== null && x.c !== null) && !!date
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try {
      await api('/api/v1/admin/purchases', { method: 'POST', body: {
        type, supplierId: type === 'PURCHASE' && supplierId ? supplierId : null, paidVia: type === 'PURCHASE' ? paidVia : null, invoiceNo: invoice.trim() || null, date,
        items: parsed.map((x) => ({ productId: x.l.productId, quantity: x.q, unit: x.l.unit, lineCost: x.c })) } })
      onDone()
    } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Record purchase" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <div className="grid grid-cols-2 gap-2">
          <Field label="Type"><select className={inputCls} value={type} onChange={(e) => setType(e.target.value as 'PURCHASE' | 'OPENING_STOCK')}><option value="PURCHASE">Bought from a supplier</option><option value="OPENING_STOCK">Opening stock (owner's own)</option></select></Field>
          <Field label="Date"><input type="date" className={inputCls} value={date} max={today()} onChange={(e) => setDate(e.target.value)} /></Field>
        </div>
        {type === 'PURCHASE' && (
          <div className="grid grid-cols-3 gap-2">
            <Field label="Supplier"><select className={inputCls} value={supplierId} onChange={(e) => setSupplierId(e.target.value)}><option value="">(none)</option>{(suppliers.data ?? []).filter((s) => s.active).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</select></Field>
            <Field label="Paid from"><select className={inputCls} value={paidVia} onChange={(e) => setPaidVia(e.target.value)}><option value="CASH">Cash</option><option value="BANK">Bank</option></select></Field>
            <Field label="Supplier invoice no."><input className={inputCls} maxLength={60} value={invoice} onChange={(e) => setInvoice(e.target.value)} /></Field>
          </div>
        )}
        <div className="space-y-2">
          {lines.map((l, i) => {
            const prod = prods.find((p) => p.id === l.productId); const units = UNITS[prod?.unitType ?? 'WEIGHT'] ?? ['kg']
            return (
              <div key={i} className="grid grid-cols-[1fr_5rem_5rem_6rem_auto] items-end gap-2">
                <Field label={i === 0 ? 'Product' : ''}><select aria-label={`Product ${i + 1}`} className={inputCls} value={l.productId} onChange={(e) => { const p = prods.find((x) => x.id === e.target.value); set(i, { productId: e.target.value, unit: (UNITS[p?.unitType ?? 'WEIGHT'] ?? ['kg'])[0] ?? 'kg' }) }}><option value="">Choose...</option>{prods.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}</select></Field>
                <Field label={i === 0 ? 'Quantity' : ''}><input aria-label={`Quantity ${i + 1}`} className={inputCls} inputMode="decimal" value={l.quantity} onChange={(e) => set(i, { quantity: e.target.value })} /></Field>
                <Field label={i === 0 ? 'Unit' : ''}><select aria-label={`Unit ${i + 1}`} className={inputCls} value={l.unit} onChange={(e) => set(i, { unit: e.target.value })}>{units.map((u) => <option key={u}>{u}</option>)}</select></Field>
                <Field label={i === 0 ? 'Total cost (₹)' : ''}><input aria-label={`Cost ${i + 1}`} className={inputCls} inputMode="decimal" value={l.cost} onChange={(e) => set(i, { cost: e.target.value })} /></Field>
                <Button variant="ghost" disabled={lines.length === 1} onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))}>Remove</Button>
              </div>
            )
          })}
          <Button variant="ghost" disabled={lines.length >= 100} onClick={() => setLines((ls) => [...ls, { productId: '', quantity: '', unit: 'kg', cost: '' }])}>Add another product</Button>
        </div>
        <p className="text-sm">Total: <strong>{money(total)}</strong>. Stock and average cost update when you save.</p>
        <ErrorNote error={error ?? products.error ?? suppliers.error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || !ok}>Save purchase</Button></div>
      </form>
    </Modal>
  )
}

function VoidDialog({ purchase, onClose, onDone }: { purchase: Purchase; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/purchases/${purchase.id}/void`, { method: 'POST', sensitive: true, body: { reason: reason.trim() } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Cancel this purchase?" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">{money(purchase.total)} on {purchase.purchaseDate}. Stock, cost and books are reversed. This is refused if any of that stock has already been sold or reserved.</p>
        <Field label="Reason"><input className={inputCls} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Keep it</Button><Button variant="danger" type="submit" disabled={busy || reason.trim().length < 3}>Cancel purchase</Button></div>
      </form>
    </Modal>
  )
}

function Suppliers() {
  const { data, error, reload } = useLoad((signal) => api<Supplier[]>('/api/v1/admin/suppliers?size=100', { signal }), [])
  const [dialog, setDialog] = useState<Supplier | 'new' | null>(null)
  return (
    <>
      <div className="flex justify-end"><Button onClick={() => setDialog('new')}>Add supplier</Button></div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Supplier</th><th>Contact</th><th>Phone</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((s) => <tr key={s.id} className="border-t border-slate-100"><td className="py-2">{s.name} {!s.active && <Badge color="red">inactive</Badge>}</td><td>{s.contactName ?? '-'}</td><td>{s.phone ?? '-'}</td><td className="text-right"><Button variant="ghost" onClick={() => setDialog(s)}>Edit</Button></td></tr>)}
            {data?.length === 0 && <tr><td colSpan={4} className="py-6 text-center text-slate-500">No suppliers yet.</td></tr>}
          </tbody>
        </table>
      </Card>
      {dialog && <SupplierDialog s={dialog === 'new' ? null : dialog} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void reload(true) }} />}
    </>
  )
}

function SupplierDialog({ s, onClose, onDone }: { s: Supplier | null; onClose: () => void; onDone: () => void }) {
  const [name, setName] = useState(s?.name ?? ''); const [contact, setContact] = useState(s?.contactName ?? ''); const [phone, setPhone] = useState(s?.phone ?? ''); const [notes, setNotes] = useState(s?.notes ?? ''); const [active, setActive] = useState(s?.active ?? true)
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(s ? `/api/v1/admin/suppliers/${s.id}` : '/api/v1/admin/suppliers', { method: s ? 'PUT' : 'POST', body: { name: name.trim(), contactName: contact.trim() || null, phone: phone.trim() || null, notes: notes.trim() || null, active } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={s ? `Edit ${s.name}` : 'Add supplier'} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <Field label="Name"><input className={inputCls} maxLength={150} value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <div className="grid grid-cols-2 gap-2">
          <Field label="Contact person"><input className={inputCls} maxLength={120} value={contact} onChange={(e) => setContact(e.target.value)} /></Field>
          <Field label="Phone"><input className={inputCls} inputMode="tel" maxLength={20} value={phone} onChange={(e) => setPhone(e.target.value)} /></Field>
        </div>
        <Field label="Notes"><input className={inputCls} maxLength={1000} value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} /> Active</label>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || name.trim().length < 2}>Save</Button></div>
      </form>
    </Modal>
  )
}
