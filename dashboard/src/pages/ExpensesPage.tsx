import { useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { Expense } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label, money, parseAmount, today } from '../format'

const CATEGORIES = ['RENT', 'ELECTRICITY', 'SALARY', 'TRANSPORT', 'PACKAGING', 'MAINTENANCE', 'MARKETING', 'LICENCES', 'OTHER']
const SIZE = 25

export function ExpensesPage() {
  const me = useMe()
  const [page, setPage] = useState(0)
  const { data, error, reload } = useLoad((signal) => api<Expense[]>('/api/v1/admin/expenses' + qs({ page, size: SIZE }), { signal }), [page])
  const [adding, setAdding] = useState(false); const [voiding, setVoiding] = useState<Expense | null>(null)
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between"><h1 className="text-xl font-semibold">Expenses</h1>{can(me, 'EXPENSE_RECORD') && <Button onClick={() => setAdding(true)}>Record expense</Button>}</div>
      <p className="text-sm text-slate-600">Expenses are never edited or deleted. A mistake is cancelled with a written reason, which keeps the books and the audit trail honest.</p>
      <ErrorNote error={error} />
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Date</th><th>Category</th><th>Description</th><th>Paid from</th><th className="text-right">Amount</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((x) => (
              <tr key={x.id} className={`border-t border-slate-100 ${x.voided ? 'text-slate-400 line-through' : ''}`}>
                <td className="py-2">{x.expenseDate}</td><td>{label(x.category)}</td><td>{x.description}{x.receiptRef && <span className="text-xs text-slate-400"> ({x.receiptRef})</span>}</td><td>{label(x.paidVia)}</td>
                <td className="text-right tabular-nums">{money(x.amount)}</td>
                <td className="text-right">{x.voided ? <Badge color="gray">cancelled</Badge> : can(me, 'EXPENSE_CORRECT') && <Button variant="ghost" onClick={() => setVoiding(x)}>Cancel...</Button>}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="py-6 text-center text-slate-500">No expenses recorded.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
      {adding && <AddDialog onClose={() => setAdding(false)} onDone={() => { setAdding(false); void reload(true) }} />}
      {voiding && <VoidDialog expense={voiding} onClose={() => setVoiding(null)} onDone={() => { setVoiding(null); void reload(true) }} />}
    </div>
  )
}

function AddDialog({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const [category, setCategory] = useState('OTHER'); const [amount, setAmount] = useState(''); const [paidVia, setPaidVia] = useState('CASH')
  const [date, setDate] = useState(today()); const [desc, setDesc] = useState(''); const [ref, setRef] = useState('')
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const amt = parseAmount(amount)
  async function go(e: FormEvent) {
    e.preventDefault(); if (amt === null) return
    setBusy(true); setError(null)
    try { await api('/api/v1/admin/expenses', { method: 'POST', body: { category, amount: amt, paidVia, date, description: desc.trim(), receiptRef: ref.trim() || null } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Record expense" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <Field label="Category"><select className={inputCls} value={category} onChange={(e) => setCategory(e.target.value)}>{CATEGORIES.map((c) => <option key={c} value={c}>{label(c)}</option>)}</select></Field>
        <div className="grid grid-cols-2 gap-2">
          <Field label="Amount (₹)"><input className={inputCls} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
          <Field label="Paid from"><select className={inputCls} value={paidVia} onChange={(e) => setPaidVia(e.target.value)}><option value="CASH">Cash</option><option value="BANK">Bank</option></select></Field>
        </div>
        <Field label="Date"><input type="date" className={inputCls} value={date} max={today()} onChange={(e) => setDate(e.target.value)} /></Field>
        <Field label="What was it for"><input className={inputCls} maxLength={200} value={desc} onChange={(e) => setDesc(e.target.value)} /></Field>
        <Field label="Bill or receipt number (optional)"><input className={inputCls} maxLength={100} value={ref} onChange={(e) => setRef(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || amt === null || desc.trim().length < 3 || !date}>Record</Button></div>
      </form>
    </Modal>
  )
}

function VoidDialog({ expense, onClose, onDone }: { expense: Expense; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/expenses/${expense.id}/void`, { method: 'POST', sensitive: true, body: { reason: reason.trim() } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Cancel this expense?" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">{money(expense.amount)} - {expense.description}. The entry stays visible, marked cancelled, and the money is put back in the books.</p>
        <Field label="Reason"><input className={inputCls} maxLength={300} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Keep it</Button><Button variant="danger" type="submit" disabled={busy || reason.trim().length < 3}>Cancel expense</Button></div>
      </form>
    </Modal>
  )
}
