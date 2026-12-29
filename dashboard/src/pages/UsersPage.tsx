import { useState, type FormEvent } from 'react'
import { api } from '../api/client'
import type { StaffUser } from '../api/types'
import { useMe } from '../auth/AuthContext'
import { can } from '../auth/permissions'
import { Badge, Button, Card, ErrorNote, Field, Modal, inputCls } from '../components/ui'
import { useLoad } from '../components/useLoad'
import { label } from '../format'

export const ROLES = ['OWNER', 'MANAGER', 'INVENTORY_STAFF', 'ORDER_STAFF', 'DELIVERY_STAFF', 'FINANCE_STAFF', 'CUSTOMER_SUPPORT'] as const

export function UsersPage() {
  const me = useMe()
  const manage = can(me, 'USER_MANAGE')
  const { data, error, reload } = useLoad((signal) => api<StaffUser[]>('/api/v1/admin/users?size=100', { signal }), [])
  const [dialog, setDialog] = useState<null | { kind: 'create' } | { kind: 'roles' | 'password'; user: StaffUser }>(null)
  const [note, setNote] = useState<unknown>(null)
  const [done, setDone] = useState('')

  async function act(path: string, text: string) {
    setNote(null); setDone('')
    try { await api(path, { method: 'POST', sensitive: true }); setDone(text); void reload(true) } catch (e) { setNote(e) }
  }

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h1 className="text-xl font-semibold">Staff</h1>
        {manage && <Button onClick={() => setDialog({ kind: 'create' })}>Add staff member</Button>}
      </div>
      <p className="text-sm text-slate-600">Every staff member signs in with a password and an authenticator-app code. There is no public sign-up: only an owner creates accounts.</p>
      <ErrorNote error={error ?? note} />
      {done && <p role="status" className="rounded bg-emerald-50 p-2 text-sm text-emerald-800">{done}</p>}
      <Card>
        <table className="w-full text-left text-sm [&_td]:px-2 [&_th]:px-2">
          <thead className="text-xs uppercase text-slate-500"><tr><th className="py-2">Name</th><th>Email</th><th>Roles</th><th>Status</th><th /></tr></thead>
          <tbody>
            {(data ?? []).map((u) => (
              <tr key={u.id} className="border-t border-slate-100">
                <td className="py-2">{u.displayName}{u.id === me.userId && <span className="text-xs text-slate-400"> (you)</span>}</td>
                <td>{u.email}</td>
                <td>{u.roles.map((r) => label(r)).join(', ') || '-'}</td>
                <td><Badge color={u.status === 'ACTIVE' ? 'green' : 'red'}>{label(u.status)}</Badge></td>
                <td className="space-x-1 text-right">
                  {manage && u.id !== me.userId && <>
                    <Button variant="ghost" onClick={() => setDialog({ kind: 'roles', user: u })}>Roles</Button>
                    <Button variant="ghost" onClick={() => setDialog({ kind: 'password', user: u })}>Reset password</Button>
                    <Button variant="ghost" onClick={() => { if (window.confirm(`Reset the authenticator for ${u.email}? They must set it up again at next sign-in.`)) void act(`/api/v1/admin/users/${u.id}/reset-mfa`, `Authenticator reset for ${u.email}.`) }}>Reset authenticator</Button>
                    <Button variant="ghost" onClick={() => void act(`/api/v1/admin/users/${u.id}/${u.status === 'ACTIVE' ? 'disable' : 'enable'}`, `${u.email} ${u.status === 'ACTIVE' ? 'disabled' : 'enabled'}.`)}>{u.status === 'ACTIVE' ? 'Disable' : 'Enable'}</Button>
                  </>}
                </td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={5} className="py-6 text-center text-slate-500">No staff yet.</td></tr>}
          </tbody>
        </table>
      </Card>
      {dialog?.kind === 'create' && <CreateDialog onClose={() => setDialog(null)} onDone={() => { setDialog(null); setDone('Staff member added. Share the temporary password in person; they must change it at first sign-in.'); void reload(true) }} />}
      {dialog?.kind === 'roles' && <RolesDialog user={dialog.user} onClose={() => setDialog(null)} onDone={() => { setDialog(null); void reload(true) }} />}
      {dialog?.kind === 'password' && <PasswordDialog user={dialog.user} onClose={() => setDialog(null)} onDone={() => { setDialog(null); setDone(`Temporary password set for ${dialog.user.email}. All their sessions were ended.`) }} />}
    </div>
  )
}

function RoleBoxes({ value, onChange }: { value: string[]; onChange: (v: string[]) => void }) {
  return (
    <fieldset className="space-y-1"><legend className="text-sm font-medium text-slate-700">Roles</legend>
      {ROLES.map((r) => (
        <label key={r} className="flex items-center gap-2 text-sm"><input type="checkbox" checked={value.includes(r)} onChange={(e) => onChange(e.target.checked ? [...value, r] : value.filter((x) => x !== r))} /> {label(r)}</label>
      ))}
    </fieldset>
  )
}

function CreateDialog({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const [email, setEmail] = useState(''); const [name, setName] = useState(''); const [pw, setPw] = useState(''); const [roles, setRoles] = useState<string[]>([])
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  const ok = /^\S+@\S+\.\S+$/.test(email) && name.trim().length > 1 && pw.length >= 12 && roles.length > 0
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api('/api/v1/admin/users', { method: 'POST', sensitive: true, body: { email: email.trim(), displayName: name.trim(), temporaryPassword: pw, roles } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title="Add staff member" onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <Field label="Name"><input className={inputCls} value={name} onChange={(e) => setName(e.target.value)} maxLength={120} /></Field>
        <Field label="Email"><input className={inputCls} type="email" value={email} onChange={(e) => setEmail(e.target.value)} maxLength={254} autoComplete="off" /></Field>
        <Field label="Temporary password" hint="At least 12 characters. They must change it at first sign-in."><input className={inputCls} type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="new-password" /></Field>
        <RoleBoxes value={roles} onChange={setRoles} />
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || !ok}>Create</Button></div>
      </form>
    </Modal>
  )
}

function RolesDialog({ user, onClose, onDone }: { user: StaffUser; onClose: () => void; onDone: () => void }) {
  const [roles, setRoles] = useState<string[]>(user.roles)
  const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/users/${user.id}/roles`, { method: 'PUT', sensitive: true, body: { roles } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Roles: ${user.displayName}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <RoleBoxes value={roles} onChange={setRoles} />
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || roles.length === 0}>Save roles</Button></div>
      </form>
    </Modal>
  )
}

function PasswordDialog({ user, onClose, onDone }: { user: StaffUser; onClose: () => void; onDone: () => void }) {
  const [pw, setPw] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState<unknown>(null)
  async function go(e: FormEvent) {
    e.preventDefault(); setBusy(true); setError(null)
    try { await api(`/api/v1/admin/users/${user.id}/reset-password`, { method: 'POST', sensitive: true, body: { temporaryPassword: pw } }); onDone() } catch (err) { setError(err); setBusy(false) }
  }
  return (
    <Modal title={`Reset password: ${user.displayName}`} onClose={onClose}>
      <form onSubmit={go} className="space-y-3">
        <p className="text-sm text-slate-600">Their current sessions end and they must choose a new password at next sign-in.</p>
        <Field label="Temporary password" hint="At least 12 characters."><input className={inputCls} type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="new-password" /></Field>
        <ErrorNote error={error} />
        <div className="flex justify-end gap-2"><Button variant="ghost" onClick={onClose}>Cancel</Button><Button type="submit" disabled={busy || pw.length < 12}>Set password</Button></div>
      </form>
    </Modal>
  )
}
