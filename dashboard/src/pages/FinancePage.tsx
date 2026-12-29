import { useState } from 'react'
import { api, qs } from '../api/client'
import type { LedgerReport, Profit, Valuation } from '../api/types'
import { Badge, Button, Card, ErrorNote, Field, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { monthStart, money, today } from '../format'

/** Every figure is computed by the server from the ledger; this page only displays it. */
export function FinancePage() {
  const [tab, setTab] = useState<'profit' | 'ledger' | 'stock'>('profit')
  const [from, setFrom] = useState(monthStart()); const [to, setTo] = useState(today())
  const bad = !from || !to || to < from
  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Finance reports</h1>
      <div className="flex flex-wrap items-end gap-3">
        <div className="flex gap-2">
          <Button variant={tab === 'profit' ? 'primary' : 'ghost'} onClick={() => setTab('profit')}>Profit</Button>
          <Button variant={tab === 'ledger' ? 'primary' : 'ghost'} onClick={() => setTab('ledger')}>Ledger</Button>
          <Button variant={tab === 'stock' ? 'primary' : 'ghost'} onClick={() => setTab('stock')}>Stock value</Button>
        </div>
        {tab !== 'stock' && <>
          <Field label="From"><input type="date" className={inputCls} value={from} max={to} onChange={(e) => setFrom(e.target.value)} /></Field>
          <Field label="To"><input type="date" className={inputCls} value={to} min={from} onChange={(e) => setTo(e.target.value)} /></Field>
        </>}
      </div>
      {bad && tab !== 'stock' ? <p role="alert" className="text-sm text-red-700">Choose a start date that is not after the end date.</p>
        : tab === 'profit' ? <ProfitView from={from} to={to} /> : tab === 'ledger' ? <LedgerView from={from} to={to} /> : <StockValue />}
    </div>
  )
}

const Row = ({ label, value, strong }: { label: string; value: number; strong?: boolean }) => (
  <tr className={strong ? 'border-t-2 border-slate-300 font-semibold' : 'border-t border-slate-100'}><td className="py-2">{label}</td><td className="text-right tabular-nums">{money(value)}</td></tr>
)

function ProfitView({ from, to }: { from: string; to: string }) {
  const { data, error } = useLoad((signal) => api<Profit>('/api/v1/admin/reports/profit' + qs({ from, to }), { signal }), [from, to])
  return (
    <Card>
      <ErrorNote error={error} />
      {data && <>
        {data.unCostedItems > 0 && <p role="alert" className="mb-3 rounded bg-amber-50 p-2 text-sm text-amber-900">{data.unCostedItems} sold item(s) had no known cost, so the profit below is overstated until their cost is entered.</p>}
        <table className="w-full text-sm">
          <tbody>
            <Row label="Sales (before tax)" value={data.revenue} /><Row label="Cost of goods sold" value={data.cogs} />
            <Row label="Gross profit" value={data.grossProfit} strong />
            <Row label="Stock written off" value={data.writeOffs} /><Row label="Expenses" value={data.expenses} /><Row label="Cash / bank over (short)" value={data.overShort} />
            <Row label="Net profit" value={data.netProfit} strong />
          </tbody>
        </table>
        <p className="mt-3 text-xs text-slate-500">Gross margin: {data.grossMarginPercent === null ? 'not available' : `${data.grossMarginPercent}%`}. {data.note ?? ''}</p>
      </>}
    </Card>
  )
}

function LedgerView({ from, to }: { from: string; to: string }) {
  const { data, error } = useLoad((signal) => api<LedgerReport>('/api/v1/admin/reports/ledger' + qs({ from, to }), { signal }), [from, to])
  return (
    <Card>
      <ErrorNote error={error} />
      {data && <>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Account</th><th>Type</th><th className="text-right">Debit</th><th className="text-right">Credit</th></tr></thead>
          <tbody>
            {data.accounts.map((a) => <tr key={a.code} className="border-t border-slate-100"><td className="py-2"><span className="font-mono text-xs text-slate-400">{a.code}</span> {a.name}</td><td>{a.type}</td><td className="text-right tabular-nums">{money(a.debit)}</td><td className="text-right tabular-nums">{money(a.credit)}</td></tr>)}
            <tr className="border-t-2 border-slate-300 font-semibold"><td className="py-2" colSpan={2}>Total</td><td className="text-right tabular-nums">{money(data.totalDebit)}</td><td className="text-right tabular-nums">{money(data.totalCredit)}</td></tr>
          </tbody>
        </table>
        <p className="mt-3 text-sm">{data.balanced ? <Badge color="green">Debits equal credits</Badge> : <Badge color="red">Debits and credits do NOT match - tell your accountant</Badge>}</p>
      </>}
    </Card>
  )
}

function StockValue() {
  const { data, error } = useLoad((signal) => api<Valuation>('/api/v1/admin/reports/inventory-valuation', { signal }), [])
  return (
    <Card>
      <ErrorNote error={error} />
      {data && <>
        <div className="mb-3 grid grid-cols-3 gap-3 text-sm">
          <div><div className="text-xs text-slate-500">Stock on shelves, at cost</div><div className="text-lg font-semibold">{money(data.physicalValue)}</div></div>
          <div><div className="text-xs text-slate-500">Stock in the books</div><div className="text-lg font-semibold">{money(data.ledgerInventoryBalance)}</div></div>
          <div><div className="text-xs text-slate-500">Difference</div><div className={`text-lg font-semibold ${data.variance === 0 ? '' : 'text-amber-700'}`}>{money(data.variance)}</div></div>
        </div>
        {data.unCostedProducts > 0 && <p role="alert" className="mb-3 rounded bg-amber-50 p-2 text-sm text-amber-900">{data.unCostedProducts} product(s) in stock have no cost yet and are valued at zero.</p>}
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Product</th><th className="text-right">On hand (base)</th><th className="text-right">Cost / unit</th><th className="text-right">Value</th></tr></thead>
          <tbody>{data.lines.map((l) => <tr key={l.productId} className="border-t border-slate-100"><td className="py-2">{l.name} <span className="font-mono text-xs text-slate-400">{l.sku}</span>{!l.costed && <> <Badge color="amber">no cost</Badge></>}</td><td className="text-right tabular-nums">{l.onHandBase} {l.baseUnit}</td><td className="text-right tabular-nums">{money(l.unitCost)}</td><td className="text-right tabular-nums">{money(l.value)}</td></tr>)}</tbody>
        </table>
      </>}
    </Card>
  )
}
