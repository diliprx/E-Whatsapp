import { useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { CustomerRow, LoyaltyView } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Modal, Field } from '../components/ui'
import { Badge, Button, Card, ErrorNote, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label } from '../format'

const SIZE = 25

/** Phone numbers arrive already masked from the server; the full number is never sent to the browser. */
export function CustomersPage() {
  const me = useMe()
  const [loyal, setLoyal] = useState<CustomerRow | null>(null)
  const [privacy, setPrivacy] = useState<CustomerRow | null>(null)
  const [phone, setPhone] = useState(''); const [applied, setApplied] = useState(''); const [page, setPage] = useState(0)
  const { data, error, reload } = useLoad((signal) => api<CustomerRow[]>('/api/v1/admin/customers' + qs({ phone: applied || undefined, page, size: SIZE }), { signal }), [applied, page])
  function search(e: FormEvent) { e.preventDefault(); setPage(0); setApplied(phone.trim()) }
  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Customers</h1>
      <form onSubmit={search} className="flex gap-2">
        <input aria-label="Phone number" className={inputCls + ' max-w-xs'} placeholder="Find by full phone number" inputMode="tel" value={phone} onChange={(e) => setPhone(e.target.value)} />
        <Button type="submit">Search</Button>
        {applied && <Button variant="ghost" onClick={() => { setPhone(''); setApplied(''); setPage(0) }}>Clear</Button>}
      </form>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Phone</th><th>Language</th><th>Marketing messages</th><th>Status</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((c) => (
              <tr key={c.id} className="border-t border-slate-100">
                <td className="py-2 font-mono">{c.maskedPhone}</td><td>{c.language.toUpperCase()}</td>
                <td>{c.marketingConsent ? <Badge color="green">Agreed</Badge> : <Badge>No consent</Badge>}</td><td>{label(c.status)}</td><td className="text-right">{can(me, 'COUPON_MANAGE') && c.maskedPhone !== '(erased)' && <Button variant="ghost" onClick={() => setLoyal(c)}>Points</Button>}{can(me, 'CUSTOMER_DATA_EXPORT') && c.maskedPhone !== '(erased)' && <Button variant="ghost" onClick={() => setPrivacy(c)}>Privacy...</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={5} className="py-6 text-center text-slate-500">No customers found.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {privacy && <PrivacyDialog c={privacy} canErase={can(me, 'CUSTOMER_ERASE')} onClose={() => setPrivacy(null)} onDone={() => { setPrivacy(null); void reload(true) }} />}
      {loyal && <LoyaltyDialog c={loyal} onClose={() => setLoyal(null)} />}
    </div>
  )
}

function LoyaltyDialog({ c, onClose }: { c: CustomerRow; onClose: () => void }) {
  const { data, error, reload } = useLoad((signal) => api<LoyaltyView>(`/api/v1/admin/loyalty/customers/${c.id}`, { signal }), [c.id])
  const [points, setPoints] = useState(''); const [reason, setReason] = useState(''); const [busy, setBusy] = useState(false); const [err, setErr] = useState<unknown>(null)
  const n = /^-?\d{1,6}$/.test(points.trim()) && Number(points) !== 0 ? Number(points) : null
  async function go(e: FormEvent) {
    e.preventDefault(); if (n === null) return
    setBusy(true); setErr(null)
    try { await api(`/api/v1/admin/loyalty/customers/${c.id}/adjust`, { method: 'POST', sensitive: true, body: { points: n, reason: reason.trim() } }); setPoints(''); setReason(''); await reload(true) } catch (x) { setErr(x) } finally { setBusy(false) }
  }
  return (
    <Modal title={`Loyalty points: ${c.maskedPhone}`} onClose={onClose}>
      <ErrorNote error={error} />
      {data && <>
        <p className="text-sm">Balance: <strong>{data.balance}</strong> points (earned in total: {data.lifetimeEarned}).</p>
        <ul className="my-2 max-h-40 overflow-auto text-xs text-slate-600">{data.recent.map((l, i) => <li key={i} className="border-t border-slate-100 py-1">{label(l.type)}: {l.points > 0 ? '+' : ''}{l.points} {l.orderNo ? `(order ${l.orderNo})` : ''} {l.reason ?? ''}</li>)}</ul>
      </>}
      <form onSubmit={go} className="space-y-2 border-t border-slate-200 pt-3">
        <div className="grid grid-cols-3 gap-2">
          <Field label="Points (+/-)"><input className={inputCls} inputMode="numeric" value={points} onChange={(e) => setPoints(e.target.value)} /></Field>
          <div className="col-span-2"><Field label="Reason (kept in the audit log)"><input className={inputCls} maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} /></Field></div>
        </div>
        <ErrorNote error={err} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Close</Button><Button type="submit" disabled={busy || n === null || reason.trim().length < 5}>Adjust points</Button></div>
      </form>
    </Modal>
  )
}

function PrivacyDialog({ c, canErase, onClose, onDone }: { c: CustomerRow; canErase: boolean; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState(''); const [confirm, setConfirm] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null); const [note, setNote] = useState('')
  async function download() {
    setBusy(true); setError(null); setNote('')
    try {
      const data = await api<unknown>(`/api/v1/admin/customers/${c.id}/export`, { sensitive: true })
      const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }))
      const a = document.createElement('a'); a.href = url; a.download = `customer-data-${c.id}.json`; a.click(); URL.revokeObjectURL(url)
      setNote('Downloaded. This file holds personal data: send it only to the customer who asked, then delete your copy.')
    } catch (e) { setError(e) } finally { setBusy(false) }
  }
  async function erase(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/customers/${c.id}/erase`, { method: 'POST', sensitive: true, body: { reason: reason.trim(), confirm } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Privacy: ${c.maskedPhone}`} onClose={onClose}>
      <div className="space-y-4">
        <div><p className="text-sm text-slate-600">A copy of everything we hold about this customer (phone, name, addresses, orders, chat).</p><Button className="mt-2" disabled={busy} onClick={() => void download()}>Download their data</Button></div>
        {canErase && (
          <form onSubmit={erase} className="space-y-2 border-t border-slate-200 pt-3">
            <p className="text-sm text-slate-600">Erasing removes the phone number, name, addresses and chat text for good. Orders and payments stay for the shop's accounts, without the customer's details. It cannot be undone and is refused while they have an order in progress.</p>
            <Field label="Why (kept in the audit log)"><input className={inputCls} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
            <Field label="Type ERASE to confirm"><input className={inputCls} value={confirm} onChange={(e) => setConfirm(e.target.value)} autoComplete="off" /></Field>
            <Button type="submit" variant="danger" disabled={busy || confirm !== 'ERASE' || reason.trim().length < 3}>Erase this customer</Button>
          </form>
        )}
        {note && <p role="status" className="text-sm text-emerald-800">{note}</p>}
        <ErrorNote error={error} />
        <div className="flex justify-end"><Button variant="ghost" onClick={onClose}>Close</Button></div>
      </div>
    </Modal>
  )
}
