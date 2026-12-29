import { useState, type FormEvent } from 'react'
import { api, qs } from '../api/client'
import type { ChatMessage, ConvSummary } from '../api/types'
import { Badge, Button, Card, ErrorNote, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { ago, dateTime } from '../format'

export function InboxPage() {
  const [filter, setFilter] = useState<'HUMAN' | ''>('HUMAN')
  const [selected, setSelected] = useState<ConvSummary | null>(null)
  const { data, error, reload } = useLoad((signal) => api<ConvSummary[]>('/api/v1/admin/conversations' + qs({ handover: filter, size: 50 }), { signal }), [filter], 15_000)

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-xl font-semibold">Chat inbox</h1>
        <label className="text-sm">Show{' '}
          <select className={inputCls + ' !w-auto'} value={filter} onChange={(e) => { setFilter(e.target.value as 'HUMAN' | ''); setSelected(null) }}>
            <option value="HUMAN">Waiting for a person</option>
            <option value="">All conversations</option>
          </select>
        </label>
      </div>
      <ErrorNote error={error} />
      <div className="grid grid-cols-[18rem_1fr] gap-4">
        <Card>
          <ul aria-label="Conversations" className="divide-y divide-slate-100">
            {(data ?? []).map((c) => (
              <li key={c.id}>
                <button className={`w-full py-2 text-left text-sm ${selected?.id === c.id ? 'font-medium text-emerald-800' : ''}`} onClick={() => setSelected(c)}>
                  <div className="flex items-center justify-between"><span>Customer {c.customerId.slice(0, 8)}</span><Badge color={c.handover === 'HUMAN' ? 'amber' : 'gray'}>{c.handover === 'HUMAN' ? 'person' : 'bot'}</Badge></div>
                  <div className="text-xs text-slate-500">last message {ago(c.lastInboundAt)}</div>
                </button>
              </li>
            ))}
            {data?.length === 0 && <li className="py-4 text-center text-sm text-slate-500">No conversations.</li>}
          </ul>
        </Card>
        {selected ? <Thread key={selected.id} conv={selected} onChanged={() => void reload(true)} /> : <Card><p className="text-sm text-slate-500">Pick a conversation.</p></Card>}
      </div>
    </div>
  )
}

function Thread({ conv, onChanged }: { conv: ConvSummary; onChanged: () => void }) {
  const [handover, setHandover] = useState(conv.handover)
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState<unknown>(null)
  const { data, error, reload } = useLoad((signal) => api<ChatMessage[]>(`/api/v1/admin/conversations/${conv.id}/messages`, { signal }), [conv.id], 10_000)

  async function act(path: 'takeover' | 'release') {
    setBusy(true); setActionError(null)
    try { await api(`/api/v1/admin/conversations/${conv.id}/${path}`, { method: 'POST' }); setHandover(path === 'takeover' ? 'HUMAN' : 'BOT'); onChanged() } catch (e) { setActionError(e) } finally { setBusy(false) }
  }
  async function send(e: FormEvent) {
    e.preventDefault()
    const t = text.trim()
    if (!t) return
    setBusy(true); setActionError(null)
    try { await api(`/api/v1/admin/conversations/${conv.id}/reply`, { method: 'POST', body: { text: t } }); setText(''); await reload(true) } catch (err) { setActionError(err) } finally { setBusy(false) }
  }

  // Messages are customer-supplied text: rendered as plain text only (React escapes it), never as HTML.
  return (
    <Card title={`Customer ${conv.customerId.slice(0, 8)}`} actions={
      handover === 'HUMAN' ? <Button variant="ghost" disabled={busy} onClick={() => void act('release')}>Hand back to bot</Button> : <Button disabled={busy} onClick={() => void act('takeover')}>Take over</Button>}>
      <ErrorNote error={error} />
      <ol aria-label="Messages" className="mb-3 max-h-[28rem] space-y-2 overflow-y-auto">
        {[...(data ?? [])].map((m) => (
          <li key={m.id} className={`max-w-[80%] rounded-lg px-3 py-2 text-sm ${m.direction === 'IN' ? 'bg-slate-100' : 'ml-auto bg-emerald-50'}`}>
            <p className="whitespace-pre-wrap break-words">{m.text}</p>
            <p className="mt-1 text-[11px] text-slate-500">{m.direction === 'OUT' ? (m.sentBy ? 'staff' : 'bot') + ' - ' + m.status.toLowerCase() + ' - ' : ''}{dateTime(m.createdAt)}</p>
          </li>
        ))}
      </ol>
      <ErrorNote error={actionError} />
      {handover === 'HUMAN' ? (
        <form onSubmit={send} className="space-y-2">
          <textarea aria-label="Reply" className={inputCls} rows={3} maxLength={1000} value={text} onChange={(e) => setText(e.target.value)} placeholder="Type a reply to the customer" />
          <div className="flex items-center justify-between"><span className="text-xs text-slate-500">Customers can only be replied to within 24 hours of their last message.</span><Button type="submit" disabled={busy || !text.trim()}>Send</Button></div>
        </form>
      ) : <p className="text-sm text-slate-500">The bot is handling this chat. Take over to reply yourself.</p>}
    </Card>
  )
}
