import { useState } from 'react'
import { api, qs } from '../api/client'
import type { AuditRow, SecurityEventRow } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { dateTime, label } from '../format'

const LIMIT = 50

/** Read-only. Audit entries are append-only on the server; nothing here can change or delete them. */
export function AuditPage() {
  const me = useMe()
  const showAudit = can(me, 'AUDIT_VIEW'); const showSec = can(me, 'SECURITY_EVENT_VIEW')
  const [tab, setTab] = useState<'audit' | 'security'>(showAudit ? 'audit' : 'security')
  return (
    <div className="space-y-4">
      <h1 className="text-xl font-semibold">Audit and security</h1>
      <div className="flex gap-2">
        {showAudit && <Button variant={tab === 'audit' ? 'primary' : 'ghost'} onClick={() => setTab('audit')}>Audit log</Button>}
        {showSec && <Button variant={tab === 'security' ? 'primary' : 'ghost'} onClick={() => setTab('security')}>Security events</Button>}
      </div>
      {tab === 'audit' && showAudit ? <AuditLog /> : <SecurityEvents />}
    </div>
  )
}

function Details({ text }: { text: string | null }) {
  if (!text || text === '{}' || text === 'null') return <span className="text-slate-400">-</span>
  return <code className="block max-w-md truncate text-xs text-slate-600" title={text}>{text}</code>
}

function AuditLog() {
  const [rows, setRows] = useState<AuditRow[]>([])
  const [before, setBefore] = useState<number | undefined>(undefined)
  const [more, setMore] = useState(true)
  const { error } = useLoad(async (signal) => {
    const page = await api<AuditRow[]>('/api/v1/admin/audit-logs' + qs({ beforeSeq: before, limit: LIMIT }), { signal })
    setRows((r) => (before === undefined ? page : [...r, ...page])); setMore(page.length === LIMIT)
    return page
  }, [before])
  return (
    <Card>
      <ErrorNote error={error} />
      <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
        <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">When</th><th>Who</th><th>Action</th><th>Item</th><th>Details</th></tr></thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.seq} className="border-t border-slate-100 align-top">
              <td className="whitespace-nowrap py-2">{dateTime(r.occurred_at)}</td><td>{r.actor_label ?? 'system'}</td><td>{label(r.action)}</td>
              <td>{r.entity_type ? `${label(r.entity_type)}` : '-'}</td><td><Details text={r.details} /></td>
            </tr>
          ))}
          {rows.length === 0 && <tr><td colSpan={5} className="py-6 text-center text-slate-500">Nothing recorded yet.</td></tr>}
        </tbody>
      </table>
      {more && rows.length > 0 && <div className="pt-3"><Button variant="ghost" onClick={() => setBefore(rows[rows.length - 1]?.seq)}>Load older entries</Button></div>}
    </Card>
  )
}

const sev: Record<string, 'red' | 'amber' | 'gray'> = { CRITICAL: 'red', HIGH: 'red', MEDIUM: 'amber' }

function SecurityEvents() {
  const [rows, setRows] = useState<SecurityEventRow[]>([])
  const [before, setBefore] = useState<string | undefined>(undefined)
  const [more, setMore] = useState(true)
  const { error } = useLoad(async (signal) => {
    const page = await api<SecurityEventRow[]>('/api/v1/admin/security-events' + qs({ before, limit: LIMIT }), { signal })
    setRows((r) => (before === undefined ? page : [...r, ...page])); setMore(page.length === LIMIT)
    return page
  }, [before])
  return (
    <Card>
      <ErrorNote error={error} />
      <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
        <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">When</th><th>Event</th><th>Severity</th><th>Address</th><th>Details</th></tr></thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.id} className="border-t border-slate-100 align-top">
              <td className="whitespace-nowrap py-2">{dateTime(r.occurred_at)}</td><td>{label(r.event_type)}</td>
              <td><Badge color={sev[r.severity] ?? 'gray'}>{label(r.severity)}</Badge></td><td className="font-mono text-xs">{r.ip ?? '-'}</td><td><Details text={r.details} /></td>
            </tr>
          ))}
          {rows.length === 0 && <tr><td colSpan={5} className="py-6 text-center text-slate-500">No events.</td></tr>}
        </tbody>
      </table>
      {more && rows.length > 0 && <div className="pt-3"><Button variant="ghost" onClick={() => setBefore(rows[rows.length - 1]?.occurred_at)}>Load older events</Button></div>}
    </Card>
  )
}
