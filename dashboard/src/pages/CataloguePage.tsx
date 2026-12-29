import { useState, type FormEvent } from 'react'
import { api, ApiError, qs } from '../api/client'
import type { Product } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { money, parseAmount } from '../format'

const SIZE = 25

export function CataloguePage() {
  const me = useMe()
  const [q, setQ] = useState('')
  const [term, setTerm] = useState('')
  const [page, setPage] = useState(0)
  const [editing, setEditing] = useState<Product | null>(null)
  const { data, error, reload } = useLoad((signal) => api<Product[]>('/api/v1/admin/catalogue/products' + qs({ q: term, page, size: SIZE }), { signal }), [term, page])
  const canPrice = can(me, 'PRICE_UPDATE')

  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Catalogue</h1>
      <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); setTerm(q.trim()); setPage(0) }} role="search">
        <input aria-label="Search products" className={inputCls + ' max-w-xs'} placeholder="Search name or SKU" value={q} onChange={(e) => setQ(e.target.value)} />
        <Button type="submit" variant="ghost">Search</Button>
      </form>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Product</th><th>SKU</th><th className="text-right">Price</th><th>Tax</th><th>Status</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((p) => (
              <tr key={p.id} className="border-t border-slate-100">
                <td className="py-2">{p.name}</td>
                <td className="font-mono text-xs">{p.sku}</td>
                <td className="text-right tabular-nums">{p.sellingPrice === null ? <Badge color="amber">no price</Badge> : <>{money(p.sellingPrice)} <span className="text-xs text-slate-500">/ {p.priceUnitQty} {p.baseUnit}</span></>}</td>
                <td>{p.taxConfigured ? <span className="text-xs text-slate-600">{p.taxClass === 'EXEMPT' ? 'exempt' : `${p.gstRate}% GST`}</span> : <Badge color="red">not set: cannot be sold</Badge>}</td>
                <td><Badge color={p.active ? 'green' : 'gray'}>{p.active ? 'active' : 'inactive'}</Badge></td>
                <td className="text-right">{canPrice && <Button variant="ghost" onClick={() => setEditing(p)}>Change price...</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No products.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {editing && <PriceDialog p={editing} onClose={() => setEditing(null)} onDone={() => { setEditing(null); void reload(true) }} />}
    </div>
  )
}

function PriceDialog({ p, onClose, onDone }: { p: Product; onClose: () => void; onDone: () => void }) {
  const [price, setPrice] = useState(p.sellingPrice === null ? '' : String(p.sellingPrice))
  const [reason, setReason] = useState('')
  const [confirmLarge, setConfirmLarge] = useState(false)
  const [needsConfirm, setNeedsConfirm] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const parsed = parseAmount(price)

  async function go(e: FormEvent) {
    e.preventDefault()
    if (parsed === null) return
    setBusy(true); setError(null)
    try {
      await api(`/api/v1/admin/catalogue/products/${p.id}/price`, { method: 'PUT', sensitive: true, body: { price: parsed, reason: reason.trim() || null, confirmLargeChange: confirmLarge } })
      onDone()
    } catch (err) {
      if (err instanceof ApiError && err.code === 'LARGE_PRICE_CHANGE') { setNeedsConfirm(true); setError(null) } else setError(err)
      setBusy(false)
    }
  }
  return (
    <Modal title={`Price for ${p.name}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">Price per {p.priceUnitQty} {p.baseUnit}, GST included. Now: {money(p.sellingPrice)}.</p>
        <Field label="New price (Rs)"><input className={inputCls} inputMode="decimal" value={price} onChange={(e) => { setPrice(e.target.value); setConfirmLarge(false); setNeedsConfirm(false) }} /></Field>
        <Field label="Reason (optional)"><input className={inputCls} maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        {needsConfirm && (
          <label className="flex items-start gap-2 rounded border border-amber-300 bg-amber-50 p-2 text-sm">
            <input type="checkbox" checked={confirmLarge} onChange={(e) => setConfirmLarge(e.target.checked)} className="mt-1" />
            <span>This is a change of more than 50%. I have checked the price is correct.</span>
          </label>
        )}
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || parsed === null || (needsConfirm && !confirmLarge)}>Save price</Button></div>
      </form>
    </Modal>
  )
}
