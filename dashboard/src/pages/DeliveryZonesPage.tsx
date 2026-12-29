import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import type { DeliveryZone } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { money, parseAmount } from '../format'

/** Pincode zones are the fallback when a customer shares no map pin. Distance pricing (free 3 km, then per km) is set by the server's delivery settings. */
export function DeliveryZonesPage() {
  const me = useMe()
  const edit = can(me, 'PRICE_UPDATE')
  const { data, error, reload } = useLoad((signal) => api<DeliveryZone[]>('/api/v1/admin/delivery-zones', { signal }), [])
  const [dialog, setDialog] = useState<DeliveryZone | 'new' | null>(null)
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between"><h1 className="text-xl font-semibold">Delivery zones</h1>{edit && <Button onClick={() => setDialog('new')}>Add zone</Button>}</div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Zone</th><th>Pincodes</th><th className="text-right">Fee</th><th className="text-right">Minimum order</th><th className="text-right">Free above</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((z) => (
              <tr key={z.id} className="border-t border-slate-100">
                <td className="py-2">{z.name} {!z.active && <Badge color="red">off</Badge>}</td><td className="font-mono text-xs">{z.pincodes.join(', ')}</td>
                <td className="text-right">{money(z.fee)}</td><td className="text-right">{money(z.minOrder)}</td><td className="text-right">{money(z.freeAbove)}</td>
                <td className="text-right">{edit && <Button variant="ghost" onClick={() => setDialog(z)}>Edit</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No zones yet.</td></tr>}
          </tbody>
        </table>
      </Card>
      {dialog && <ZoneDialog zone={dialog === 'new' ? null : dialog} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void reload(true) }} />}
    </div>
  )
}

function ZoneDialog({ zone, onClose, onDone }: { zone: DeliveryZone | null; onClose: () => void; onDone: () => void }) {
  const [name, setName] = useState(zone?.name ?? ''); const [pins, setPins] = useState(zone?.pincodes.join(', ') ?? '')
  const [fee, setFee] = useState(zone ? String(zone.fee) : ''); const [min, setMin] = useState(zone?.minOrder != null ? String(zone.minOrder) : ''); const [free, setFree] = useState(zone?.freeAbove != null ? String(zone.freeAbove) : '')
  const [active, setActive] = useState(zone?.active ?? true)
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const list = pins.split(/[\s,]+/).filter(Boolean)
  const feeN = fee.trim() === '0' ? 0 : parseAmount(fee); const minN = min.trim() ? parseAmount(min) : null; const freeN = free.trim() ? parseAmount(free) : null
  const ok = name.trim().length > 1 && list.length > 0 && list.every((p) => /^\d{6}$/.test(p)) && feeN !== null && (!min.trim() || minN !== null) && (!free.trim() || freeN !== null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try {
      const body = { name: name.trim(), pincodes: list, fee: feeN, minOrder: minN, freeAbove: freeN, active }
      await api(zone ? `/api/v1/admin/delivery-zones/${zone.id}` : '/api/v1/admin/delivery-zones', { method: zone ? 'PUT' : 'POST', sensitive: true, body }); onDone()
    } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={zone ? `Edit ${zone.name}` : 'Add delivery zone'} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <Field label="Zone name"><input className={inputCls} value={name} onChange={(e) => setName(e.target.value)} maxLength={80} /></Field>
        <Field label="Pincodes" hint="6-digit codes separated by commas or spaces."><input className={inputCls} value={pins} onChange={(e) => setPins(e.target.value)} /></Field>
        <div className="grid grid-cols-3 gap-2">
          <Field label="Fee (₹)"><input className={inputCls} inputMode="decimal" value={fee} onChange={(e) => setFee(e.target.value)} /></Field>
          <Field label="Min order (₹)"><input className={inputCls} inputMode="decimal" value={min} onChange={(e) => setMin(e.target.value)} /></Field>
          <Field label="Free above (₹)"><input className={inputCls} inputMode="decimal" value={free} onChange={(e) => setFree(e.target.value)} /></Field>
        </div>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} /> Delivering to this zone</label>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || !ok}>Save</Button></div>
      </form>
    </Modal>
  )
}
