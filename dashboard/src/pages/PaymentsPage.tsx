import { useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api, qs } from '../api/client'
import type { Payment, PaymentStatus } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, money, parseAmount } from '../format'

const TABS: { key: PaymentStatus; text: string }[] = [{ key: 'SUBMITTED', text: 'Awaiting verification' }, { key: 'VERIFIED', text: 'Verified' }, { key: 'REJECTED', text: 'Rejected' }]
const SIZE = 25

export function PaymentsPage() {
  const me = useMe()
  const [tab, setTab] = useState<PaymentStatus>('SUBMITTED')
  const [page, setPage] = useState(0)
  const [acting, setActing] = useState<{ p: Payment; kind: 'verify' | 'reject' } | null>(null)
  const { data, error, reload } = useLoad((signal) => api<Payment[]>('/api/v1/admin/payments' + qs({ status: tab, page, size: SIZE }), { signal }), [tab, page], 30_000)
  const verifier = can(me, 'PAYMENT_VERIFY')

  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Payments</h1>
      <div role="tablist" className="flex gap-2">
        {TABS.map((t) => <button key={t.key} role="tab" aria-selected={tab === t.key} onClick={() => { setTab(t.key); setPage(0) }}
          className={`rounded px-3 py-1.5 text-sm ${tab === t.key ? 'bg-emerald-700 text-white' : 'bg-white border border-slate-300'}`}>{t.text}</button>)}
      </div>
      {tab === 'SUBMITTED' && <p className="text-sm text-slate-600">A customer's UPI reference or screenshot is <strong>not proof of payment</strong>. Check the amount and reference in your bank or UPI app, then verify.</p>}
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Order</th><th className="text-right">Order total</th><th>Customer says</th><th>Bank reference</th><th>Status</th><th>When</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((p) => (
              <tr key={p.id} className="border-t border-slate-100 align-top">
                <td className="py-2"><Link className="font-medium text-emerald-800 underline" to={`/orders/${p.orderId}`}>{p.orderNo}</Link></td>
                <td className="text-right tabular-nums">{money(p.orderTotal)}</td>
                <td className="font-mono text-xs">{p.claimedRef ?? '-'}</td>
                <td className="font-mono text-xs">{p.bankReference ?? '-'}</td>
                <td><Badge color={p.status === 'VERIFIED' ? 'green' : p.status === 'REJECTED' ? 'red' : 'amber'}>{p.status.toLowerCase()}</Badge>{p.rejectReason && <div className="text-xs text-slate-500">{p.rejectReason}</div>}</td>
                <td>{dateTime(p.verifiedAt ?? p.createdAt)}</td>
                <td className="whitespace-nowrap text-right">
                  {verifier && p.status === 'SUBMITTED' && <><Button onClick={() => setActing({ p, kind: 'verify' })}>Verify...</Button>{' '}<Button variant="ghost" onClick={() => setActing({ p, kind: 'reject' })}>Reject...</Button></>}
                </td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={7} className="py-6 text-center text-slate-500">Nothing here.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {acting?.kind === 'verify' && <VerifyDialog p={acting.p} onClose={() => setActing(null)} onDone={() => { setActing(null); void reload(true) }} />}
      {acting?.kind === 'reject' && <RejectDialog p={acting.p} onClose={() => setActing(null)} onDone={() => { setActing(null); void reload(true) }} />}
    </div>
  )
}

function VerifyDialog({ p, onClose, onDone }: { p: Payment; onClose: () => void; onDone: () => void }) {
  const [ref, setRef] = useState('')
  const [amount, setAmount] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const parsed = parseAmount(amount)
  async function go(e: FormEvent) {
    e.preventDefault()
    if (parsed === null) return
    setBusy(true); setError(null)
    try { await api(`/api/v1/admin/payments/${p.id}/verify`, { method: 'POST', sensitive: true, body: { bankReference: ref.trim(), amount: parsed } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Verify payment for ${p.orderNo}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">Type what you see in your <strong>bank or UPI statement</strong>. The server compares the amount to the order total ({money(p.orderTotal)}) and refuses a reference that was already used.</p>
        <Field label="Amount received (Rs)"><input className={inputCls} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
        <Field label="Bank / UPI reference"><input className={inputCls} value={ref} onChange={(e) => setRef(e.target.value)} maxLength={40} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || parsed === null || ref.trim().length < 6}>Verify payment</Button></div>
      </form>
    </Modal>
  )
}

function RejectDialog({ p, onClose, onDone }: { p: Payment; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/payments/${p.id}/reject`, { method: 'POST', sensitive: true, body: { reason: reason.trim() } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Reject claim for ${p.orderNo}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <Field label="Reason (kept in the audit log)"><textarea className={inputCls} rows={3} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" variant="danger" disabled={busy || reason.trim().length < 3}>Reject claim</Button></div>
      </form>
    </Modal>
  )
}
