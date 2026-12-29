import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, qs } from '../api/client'
import type { OrderStatus, OrderSummary } from '../api/types'
import { Badge, Card, ErrorNote, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label, money } from '../format'

export const STATUS_COLOR: Record<OrderStatus, 'gray' | 'green' | 'amber' | 'red' | 'blue'> = {
  PENDING_PAYMENT: 'amber', CONFIRMED: 'blue', PREPARING: 'blue', READY: 'blue', OUT_FOR_DELIVERY: 'blue', DELIVERY_FAILED: 'red',
  DELIVERED: 'green', COMPLETED: 'green', CANCELLED: 'gray', EXPIRED: 'gray',
}
const STATUSES = Object.keys(STATUS_COLOR) as OrderStatus[]
const SIZE = 25

export function OrdersPage() {
  const [status, setStatus] = useState('')
  const [page, setPage] = useState(0)
  const { data, error, loading } = useLoad((signal) => api<OrderSummary[]>('/api/v1/admin/orders' + qs({ status, page, size: SIZE }), { signal }), [status, page], 30_000)

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-xl font-semibold">Orders</h1>
        <label className="text-sm">Status{' '}
          <select className={inputCls + ' !w-auto'} value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }} aria-label="Filter by status">
            <option value="">All</option>
            {STATUSES.map((s) => <option key={s} value={s}>{label(s)}</option>)}
          </select>
        </label>
      </div>
      <ErrorNote error={error} />
      <Card>
        {loading && !data ? <p className="text-sm text-slate-500">Loading...</p> : (
          <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
            <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Order</th><th>Status</th><th>Type</th><th className="text-right">Total</th><th>Placed</th></tr></thead>
            <tbody>
              {(data ?? []).map((o) => (
                <tr key={o.id} className="border-t border-slate-100">
                  <td className="py-2"><Link className="font-medium text-emerald-800 underline" to={`/orders/${o.id}`}>{o.orderNo}</Link></td>
                  <td><Badge color={STATUS_COLOR[o.status]}>{label(o.status)}</Badge></td>
                  <td>{label(o.fulfilmentType)}</td>
                  <td className="text-right tabular-nums">{money(o.total)}</td>
                  <td>{dateTime(o.createdAt)}</td>
                </tr>
              ))}
              {data?.length === 0 && <tr><td colSpan={5} className="py-6 text-center text-slate-500">No orders.</td></tr>}
            </tbody>
          </table>
        )}
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
    </div>
  )
}
