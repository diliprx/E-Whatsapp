import { useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api } from '../api/client'
import type { OrderStatus, OrderView } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label, money, qty } from '../format'
import { STATUS_COLOR } from './OrdersPage'

/** What staff may do next. A convenience mirror of the server's state machine: the server decides and refuses anything else. */
export function nextSteps(status: OrderStatus, fulfilment: 'PICKUP' | 'DELIVERY'): OrderStatus[] {
  switch (status) {
    case 'CONFIRMED': return ['PREPARING']
    case 'PREPARING': return ['READY']
    case 'READY': return fulfilment === 'DELIVERY' ? ['OUT_FOR_DELIVERY'] : ['COMPLETED']
    case 'OUT_FOR_DELIVERY': return ['DELIVERED', 'DELIVERY_FAILED']
    case 'DELIVERY_FAILED': return ['OUT_FOR_DELIVERY']
    default: return []
  }
}
export const cancellable = (s: OrderStatus) => ['PENDING_PAYMENT', 'CONFIRMED', 'PREPARING', 'READY', 'DELIVERY_FAILED'].includes(s)

export function OrderDetailPage() {
  const { id = '' } = useParams()
  const me = useMe()
  const { data: o, error, reload } = useLoad((signal) => api<OrderView>(`/api/v1/admin/orders/${id}`, { signal }), [id])
  const [actionError, setActionError] = useState<unknown>(null)
  const [cancelling, setCancelling] = useState(false)
  const [busy, setBusy] = useState(false)

  async function advance(to: OrderStatus) {
    setBusy(true); setActionError(null)
    try { await api(`/api/v1/admin/orders/${id}/status`, { method: 'POST', body: { to } }); await reload(true) } catch (e) { setActionError(e) } finally { setBusy(false) }
  }

  if (error) return <ErrorNote error={error} />
  if (!o) return <p className="text-sm text-slate-500">Loading...</p>
  const manage = can(me, 'ORDER_MANAGE')

  return (
    <div className="space-y-4">
      <div className="flex items-center gap-3">
        <Link to="/orders" className="text-sm text-slate-500 underline">Orders</Link>
        <h1 className="text-xl font-semibold">{o.orderNo}</h1>
        <Badge color={STATUS_COLOR[o.status]}>{label(o.status)}</Badge>
        <Badge>{label(o.fulfilmentType)}</Badge>
      </div>
      {o.refundRequired && <div role="status" className="rounded border border-amber-300 bg-amber-50 p-3 text-sm text-amber-900">This order was paid and then cancelled: a refund is owed.</div>}
      {o.status === 'PENDING_PAYMENT' && <p className="text-sm text-slate-600">Waiting for payment (held until {dateTime(o.expiresAt)}). Payment is confirmed only when a payment is <Link className="underline" to="/payments">verified</Link>, not from here.</p>}
      <ErrorNote error={actionError} />
      <Card title="Items">
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-1">Item</th><th>Qty</th><th className="text-right">Rate</th><th className="text-right">Amount</th></tr></thead>
          <tbody>
            {o.items.map((i) => (
              <tr key={i.productId} className="border-t border-slate-100">
                <td className="py-1">{i.name} <span className="text-xs text-slate-400">{i.sku}</span></td>
                <td>{qty(i.quantityBase, i.baseUnit === 'g' ? 'WEIGHT' : i.baseUnit === 'ml' ? 'VOLUME' : 'COUNT')}</td>
                <td className="text-right tabular-nums">{money(i.unitPrice)}</td>
                <td className="text-right tabular-nums">{money(i.lineTotal)}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <dl className="mt-3 ml-auto w-64 space-y-1 text-sm">
          {o.discountTotal > 0 && <Row k="Discount" v={'-' + money(o.discountTotal)} />}
          <Row k="Goods (GST included)" v={money(o.subtotal)} />
          <Row k="GST included" v={money(o.taxIncluded)} muted />
          <Row k="Delivery" v={money(o.deliveryFee)} />
          <div className="flex justify-between border-t border-slate-200 pt-1 font-semibold"><dt>Total</dt><dd className="tabular-nums">{money(o.total)}</dd></div>
        </dl>
      </Card>
      {o.fulfilmentType === 'DELIVERY' && <Card title="Delivery address"><p className="whitespace-pre-wrap text-sm">{o.deliveryAddress}</p></Card>}
      {manage && (nextSteps(o.status, o.fulfilmentType).length > 0 || cancellable(o.status)) && (
        <Card title="Update order">
          <div className="flex flex-wrap gap-2">
            {nextSteps(o.status, o.fulfilmentType).map((s) => <Button key={s} disabled={busy} onClick={() => void advance(s)}>Mark {label(s).toLowerCase()}</Button>)}
            {cancellable(o.status) && <Button variant="danger" disabled={busy} onClick={() => setCancelling(true)}>Cancel order...</Button>}
          </div>
        </Card>
      )}
      {cancelling && <CancelDialog id={id} onClose={() => setCancelling(false)} onDone={() => { setCancelling(false); void reload(true) }} />}
    </div>
  )
}

function Row({ k, v, muted }: { k: string; v: string; muted?: boolean }) {
  return <div className={`flex justify-between ${muted ? 'text-slate-500' : ''}`}><dt>{k}</dt><dd className="tabular-nums">{v}</dd></div>
}

function CancelDialog({ id, onClose, onDone }: { id: string; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/orders/${id}/cancel`, { method: 'POST', body: { reason: reason.trim() } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Cancel this order?" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">Stock is released and the customer is told. If the order was already paid, a refund will be owed.</p>
        <Field label="Reason (kept in the audit log)"><textarea className={inputCls} rows={3} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Keep order</Button><Button type="submit" variant="danger" disabled={busy || reason.trim().length < 3}>Cancel order</Button></div>
      </form>
    </Modal>
  )
}
