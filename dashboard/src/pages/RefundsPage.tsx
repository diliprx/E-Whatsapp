import { useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api, qs } from '../api/client'
import type { Refund } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label, money } from '../format'

const STATUSES = ['REQUESTED', 'APPROVED', 'PAID', 'REJECTED']
const COLOR: Record<string, 'amber' | 'blue' | 'green' | 'red' | 'gray'> = { REQUESTED: 'amber', APPROVED: 'blue', PAID: 'green', REJECTED: 'red' }

/** Money is paid back OUTSIDE this system (UPI/bank/cash); here staff record who approved it and the payout reference. */
export function RefundsPage() {
  const me = useMe()
  const [status, setStatus] = useState('REQUESTED')
  const { data, error, reload } = useLoad((signal) => api<Refund[]>('/api/v1/admin/refunds' + qs({ status: status || undefined }), { signal }), [status])
  const [dialog, setDialog] = useState<{ kind: 'approve' | 'reject' | 'paid'; r: Refund } | null>(null)
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-xl font-semibold">Refunds</h1>
        <select aria-label="Status" className={inputCls + ' max-w-48'} value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All</option>{STATUSES.map((s) => <option key={s} value={s}>{label(s)}</option>)}</select>
      </div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Order</th><th>Requested</th><th>Reason</th><th className="text-right">Amount</th><th>Status</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((r) => (
              <tr key={r.id} className="border-t border-slate-100">
                <td className="py-2"><Link className="underline" to={`/orders/${r.orderId}`}>{r.orderNo}</Link></td><td>{dateTime(r.createdAt)}</td><td>{r.reason}</td>
                <td className="text-right tabular-nums">{money(r.amount)}</td>
                <td><Badge color={COLOR[r.status] ?? 'gray'}>{label(r.status)}</Badge>{r.selfApproved && <> <Badge color="amber">self-approved</Badge></>}{r.payoutReference && <span className="ml-1 font-mono text-xs text-slate-400">{r.payoutReference}</span>}</td>
                <td className="space-x-1 text-right">
                  {r.status === 'REQUESTED' && can(me, 'REFUND_APPROVE') && <><Button variant="ghost" onClick={() => setDialog({ kind: 'approve', r })}>Approve</Button><Button variant="ghost" onClick={() => setDialog({ kind: 'reject', r })}>Reject</Button></>}
                  {r.status === 'APPROVED' && can(me, 'PAYMENT_VERIFY') && <Button variant="ghost" onClick={() => setDialog({ kind: 'paid', r })}>Mark paid...</Button>}
                </td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No refunds in this list.</td></tr>}
          </tbody>
        </table>
      </Card>
      {dialog && <ActionDialog {...dialog} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void reload(true) }} />}
    </div>
  )
}

function ActionDialog({ kind, r, onClose, onDone }: { kind: 'approve' | 'reject' | 'paid'; r: Refund; onClose: () => void; onDone: () => void }) {
  const [text, setText] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const cfg = { approve: { title: 'Approve refund', path: 'approve', field: 'Note (optional)', body: { note: text.trim() || null }, ok: true },
    reject: { title: 'Reject refund', path: 'reject', field: 'Reason', body: { reason: text.trim() }, ok: text.trim().length >= 3 },
    paid: { title: 'Mark refund paid', path: 'mark-paid', field: 'Payout reference (UPI/bank/cash slip)', body: { payoutReference: text.trim() }, ok: text.trim().length >= 3 } }[kind]
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/refunds/${r.id}/${cfg.path}`, { method: 'POST', sensitive: true, body: cfg.body }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={cfg.title} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">{r.orderNo}: {money(r.amount)}. {kind === 'paid' ? 'Record this only after the money has really been sent back to the customer.' : kind === 'approve' ? 'Approving does not send money; it lets finance pay it out.' : ''}</p>
        <Field label={cfg.field}><input className={inputCls} maxLength={300} value={text} onChange={(e) => setText(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" variant={kind === 'reject' ? 'danger' : 'primary'} disabled={busy || !cfg.ok}>{kind === 'paid' ? 'Mark paid' : label(kind)}</Button></div>
      </form>
    </Modal>
  )
}
