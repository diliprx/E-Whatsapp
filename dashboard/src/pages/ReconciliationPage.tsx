import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import type { Reconciliation } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label, money, today } from '../format'

/** Compares what you counted (cash drawer) or what the bank statement says with what the books say. Results are permanent records. */
export function ReconciliationPage() {
  const me = useMe()
  const { data, error, reload } = useLoad((signal) => api<Reconciliation[]>('/api/v1/admin/reconciliations', { signal }), [])
  const [adding, setAdding] = useState(false)
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between"><h1 className="text-xl font-semibold">Cash and bank check</h1>{can(me, 'RECONCILIATION_MANAGE') && <Button onClick={() => setAdding(true)}>New check</Button>}</div>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">As of</th><th>Account</th><th className="text-right">You counted</th><th className="text-right">Books say</th><th className="text-right">Difference</th><th>Result</th><th>Note</th></tr></thead>
          <tbody>
            {(data ?? []).map((r) => (
              <tr key={r.id} className="border-t border-slate-100">
                <td className="py-2">{r.asOf}</td><td>{label(r.account)}</td><td className="text-right tabular-nums">{money(r.statementBalance)}</td><td className="text-right tabular-nums">{money(r.ledgerBalance)}</td>
                <td className={`text-right tabular-nums ${r.difference === 0 ? '' : 'text-amber-700'}`}>{money(r.difference)}</td>
                <td><Badge color={r.status === 'MATCHED' ? 'green' : 'amber'}>{label(r.status)}</Badge>{r.adjustmentPosted && <> <Badge color="blue">adjusted</Badge></>}</td><td>{r.note ?? ''}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={7} className="py-6 text-center text-slate-500">No checks yet.</td></tr>}
          </tbody>
        </table>
      </Card>
      {adding && <CheckDialog onClose={() => setAdding(false)} onDone={() => { setAdding(false); void reload(true) }} />}
    </div>
  )
}

function CheckDialog({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const [account, setAccount] = useState('CASH'); const [asOf, setAsOf] = useState(today()); const [balance, setBalance] = useState(''); const [note, setNote] = useState(''); const [post, setPost] = useState(false)
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const n = /^-?\d{1,10}(\.\d{1,2})?$/.test(balance.trim()) ? Number(balance) : null
  async function go(e: FormEvent) {
    e.preventDefault(); if (n === null) return
    setBusy(true); setError(null)
    try { await api('/api/v1/admin/reconciliations', { method: 'POST', sensitive: true, body: { account, asOf, statementBalance: n, note: note.trim() || null, postAdjustment: post } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="New cash or bank check" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <div className="grid grid-cols-2 gap-2">
          <Field label="Account"><select className={inputCls} value={account} onChange={(e) => setAccount(e.target.value)}><option value="CASH">Cash drawer</option><option value="BANK">Bank account</option></select></Field>
          <Field label="As of"><input type="date" className={inputCls} value={asOf} max={today()} onChange={(e) => setAsOf(e.target.value)} /></Field>
        </div>
        <Field label={account === 'CASH' ? 'Cash you counted (₹)' : 'Balance on the bank statement (₹)'}><input className={inputCls} inputMode="decimal" value={balance} onChange={(e) => setBalance(e.target.value)} /></Field>
        <Field label="Note" hint="Required if the numbers differ: say why."><input className={inputCls} maxLength={300} value={note} onChange={(e) => setNote(e.target.value)} /></Field>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={post} onChange={(e) => setPost(e.target.checked)} /> If different, also record the difference in the books (over/short)</label>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || n === null}>Save check</Button></div>
      </form>
    </Modal>
  )
}
