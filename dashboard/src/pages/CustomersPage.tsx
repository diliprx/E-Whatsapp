import { useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { CustomerRow } from '../api/types'
import { Badge, Button, Card, ErrorNote, Pager, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label } from '../format'

const SIZE = 25

/** Phone numbers arrive already masked from the server; the full number is never sent to the browser. */
export function CustomersPage() {
  const [phone, setPhone] = useState(''); const [applied, setApplied] = useState(''); const [page, setPage] = useState(0)
  const { data, error } = useLoad((signal) => api<CustomerRow[]>('/api/v1/admin/customers' + qs({ phone: applied || undefined, page, size: SIZE }), { signal }), [applied, page])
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
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Phone</th><th>Language</th><th>Marketing messages</th><th>Status</th></tr></thead>
          <tbody>
            {(data ?? []).map((c) => (
              <tr key={c.id} className="border-t border-slate-100">
                <td className="py-2 font-mono">{c.maskedPhone}</td><td>{c.language.toUpperCase()}</td>
                <td>{c.marketingConsent ? <Badge color="green">Agreed</Badge> : <Badge>No consent</Badge>}</td><td>{label(c.status)}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={4} className="py-6 text-center text-slate-500">No customers found.</td></tr>}
          </tbody>
        </table>
        <Pager page={page} onPage={setPage} hasMore={(data?.length ?? 0) === SIZE} />
      </Card>
    </div>
  )
}
