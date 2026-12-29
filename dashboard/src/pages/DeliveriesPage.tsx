import { useState } from 'react'
import { api } from '../api/client'
import type { OrderSummary, OrderView } from '../api/types'
import { Badge, Button, Card, ErrorNote } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label, money } from '../format'

/** For delivery staff: only orders assigned to the signed-in person (the server enforces this, not the screen). */
export function DeliveriesPage() {
  const { data, error, reload } = useLoad((signal) => api<OrderSummary[]>('/api/v1/admin/deliveries/mine', { signal }), [], 30_000)
  const [open, setOpen] = useState<string | null>(null)
  const [detail, setDetail] = useState<OrderView | null>(null); const [err, setErr] = useState<unknown>(null); const [busy, setBusy] = useState(false)
  async function show(id: string) {
    setOpen(id); setDetail(null); setErr(null)
    try { setDetail(await api<OrderView>(`/api/v1/admin/deliveries/${id}`)) } catch (e) { setErr(e) }
  }
  async function update(id: string, to: 'DELIVERED' | 'DELIVERY_FAILED' | 'OUT_FOR_DELIVERY') {
    setBusy(true); setErr(null)
    try { await api(`/api/v1/admin/deliveries/${id}/status`, { method: 'POST', body: { to } }); await reload(true); await show(id) } catch (e) { setErr(e) } finally { setBusy(false) }
  }
  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">My deliveries</h1>
      <ErrorNote error={error ?? err} />
      <div className="grid gap-4 md:grid-cols-2">
        <Card>
          <ul className="divide-y divide-slate-100">
            {(data ?? []).map((o) => (
              <li key={o.id}><button className={`flex w-full items-center justify-between py-2 text-left text-sm ${open === o.id ? 'font-semibold' : ''}`} onClick={() => void show(o.id)}><span>{o.orderNo} <span className="text-slate-400">{dateTime(o.createdAt)}</span></span><span><Badge>{label(o.status)}</Badge> {money(o.total)}</span></button></li>
            ))}
            {data?.length === 0 && <li className="py-6 text-center text-sm text-slate-500">Nothing assigned to you.</li>}
          </ul>
        </Card>
        {detail && (
          <Card title={detail.orderNo}>
            <p className="whitespace-pre-wrap text-sm">{detail.deliveryAddress ?? 'No address'}</p>
            <ul className="my-2 text-sm text-slate-600">{detail.items.map((i) => <li key={i.productId}>{i.name}</li>)}</ul>
            <p className="text-sm">Order total: <strong>{money(detail.total)}</strong></p>
            <div className="mt-3 flex gap-2">
              {detail.status === 'READY' || detail.status === 'DELIVERY_FAILED' ? <Button disabled={busy} onClick={() => void update(detail.id, 'OUT_FOR_DELIVERY')}>Start delivery</Button> : null}
              {detail.status === 'OUT_FOR_DELIVERY' && <><Button disabled={busy} onClick={() => void update(detail.id, 'DELIVERED')}>Delivered</Button><Button variant="danger" disabled={busy} onClick={() => void update(detail.id, 'DELIVERY_FAILED')}>Could not deliver</Button></>}
            </div>
          </Card>
        )}
      </div>
    </div>
  )
}
