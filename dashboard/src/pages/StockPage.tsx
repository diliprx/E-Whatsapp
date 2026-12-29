import { useMemo, useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { StockRow } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label, qty } from '../format'

const SIZE = 25
const KINDS = ['RECEIPT', 'RETURN', 'ADJUSTMENT_UP', 'ADJUSTMENT_DOWN', 'SPOILAGE', 'OPENING'] as const
const UNITS: Record<string, string[]> = { WEIGHT: ['kg', 'g'], VOLUME: ['l', 'ml'], COUNT: ['piece', 'pack', 'bundle'] }

export function StockPage() {
  const me = useMe()
  const [lowOnly, setLowOnly] = useState(false)
  const [page, setPage] = useState(0)
  const [adjusting, setAdjusting] = useState<StockRow | null>(null)
  const { data, error, reload } = useLoad((signal) => api<StockRow[]>('/api/v1/admin/inventory' + qs({ lowOnly, page, size: SIZE }), { signal }), [lowOnly, page], 60_000)
  const adjust = can(me, 'INVENTORY_ADJUST')

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-xl font-semibold">Stock</h1>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={lowOnly} onChange={(e) => { setLowOnly(e.target.checked); setPage(0) }} /> Low stock only</label>
      </div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Product</th><th className="text-right">On hand</th><th className="text-right">Reserved</th><th className="text-right">Available</th><th className="text-right">Reorder at</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((r) => (
              <tr key={r.product_id} className="border-t border-slate-100">
                <td className="py-2">{r.name} <span className="font-mono text-xs text-slate-400">{r.sku}</span>{r.low_stock && <> <Badge color="red">low</Badge></>}</td>
                <td className="text-right tabular-nums">{qty(Number(r.on_hand), r.unit_type)}</td>
                <td className="text-right tabular-nums">{qty(Number(r.reserved), r.unit_type)}</td>
                <td className="text-right tabular-nums">{qty(Number(r.available), r.unit_type)}</td>
                <td className="text-right tabular-nums">{qty(Number(r.reorder_threshold), r.unit_type)}</td>
                <td className="text-right">{adjust && <Button variant="ghost" onClick={() => setAdjusting(r)}>Adjust...</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">Nothing to show.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {adjusting && <AdjustDialog row={adjusting} onClose={() => setAdjusting(null)} onDone={() => { setAdjusting(null); void reload(true) }} />}
    </div>
  )
}

function AdjustDialog({ row, onClose, onDone }: { row: StockRow; onClose: () => void; onDone: () => void }) {
  const units = UNITS[row.unit_type] ?? ['piece']
  const [kind, setKind] = useState<(typeof KINDS)[number]>('RECEIPT')
  const [quantity, setQuantity] = useState('')
  const [unit, setUnit] = useState(units[0] ?? 'piece')
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const key = useMemo(() => crypto.randomUUID(), [])            // one key per opened dialog: a double click or retry cannot adjust twice
  const q = /^\d{1,10}(\.\d{1,3})?$/.test(quantity.trim()) && Number(quantity) > 0 ? Number(quantity) : null

  async function go(e: FormEvent) {
    e.preventDefault()
    if (q === null) return
    setBusy(true); setError(null)
    try { await api(`/api/v1/admin/inventory/${row.product_id}/adjust`, { method: 'POST', body: { kind, quantity: q, unit, reason: reason.trim(), idempotencyKey: key } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Adjust stock: ${row.name}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">On hand now: {qty(Number(row.on_hand), row.unit_type)}. Every change is recorded with your name and reason.</p>
        <Field label="Type"><select className={inputCls} value={kind} onChange={(e) => setKind(e.target.value as (typeof KINDS)[number])}>{KINDS.map((k) => <option key={k} value={k}>{label(k)}</option>)}</select></Field>
        <div className="grid grid-cols-2 gap-2">
          <Field label="Quantity"><input className={inputCls} inputMode="decimal" value={quantity} onChange={(e) => setQuantity(e.target.value)} /></Field>
          <Field label="Unit"><select className={inputCls} value={unit} onChange={(e) => setUnit(e.target.value)}>{units.map((u) => <option key={u}>{u}</option>)}</select></Field>
        </div>
        <Field label="Reason"><input className={inputCls} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || q === null || reason.trim().length < 3}>Save</Button></div>
      </form>
    </Modal>
  )
}
