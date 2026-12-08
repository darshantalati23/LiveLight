/** Co-hosts in a live room. The demonstration has its own panel, OrganizersPanel. */
import { useState } from 'react'
import type { FormEvent } from 'react'
import { useToast } from '../../components/Toasts'
import { Button, Check, Dialog, Field, Notice, OneTimeLink } from '../../components/ui'
import { rejection } from '../../domain/messages'
import type { Organizer, OrganizerRole, Permission } from '../../domain/types'
import type { Outcome } from '../../services/competitionService'
import { request } from '../../services/live/api'
import { useHost } from './context'
import { PERMISSION_LABEL, PROFILES, ROLE_LABEL } from './panels'

function RoleFields({ role, custom, onRole, onCustom }: { role: OrganizerRole; custom: Permission[]; onRole: (r: OrganizerRole) => void; onCustom: (p: Permission[]) => void }) {
  return (
    <>
      <Field label="Role">
        {(p) => (
          <select {...p} className="select select--sm" value={role} onChange={(e) => onRole(e.target.value as OrganizerRole)}>
            {Object.entries(ROLE_LABEL).map(([value, label]) => (
              <option key={value} value={value}>{label}</option>
            ))}
          </select>
        )}
      </Field>
      {role === 'custom' ? (
        <div>
          {(Object.keys(PERMISSION_LABEL) as Permission[]).map((permission) => (
            <Check key={permission} label={PERMISSION_LABEL[permission]} checked={custom.includes(permission)} onChange={(on) => onCustom(on ? [...custom, permission] : custom.filter((p) => p !== permission))} />
          ))}
        </div>
      ) : (
        <p className="small muted">Can: {PROFILES[role].map((p) => PERMISSION_LABEL[p].toLowerCase()).join(', ')}.</p>
      )}
    </>
  )
}

const chosen = (role: OrganizerRole, custom: Permission[]) => (role === 'custom' ? custom : PROFILES[role])

function status(o: Organizer) {
  if (o.accepted) return 'Joined'
  return o.inviteExpiresAt && o.inviteExpiresAt > Date.now() ? 'Link not used yet' : 'Link expired'
}

export function CrewPanel() {
  const { room } = useHost()
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const [name, setName] = useState('')
  const [role, setRole] = useState<OrganizerRole>('quizmaster')
  const [custom, setCustom] = useState<Permission[]>(['adjudicate'])
  /** Shown once. The server keeps only a hash, so it cannot be shown again. */
  const [link, setLink] = useState<{ name: string; url: string } | null>(null)
  const [editing, setEditing] = useState<{ id: string; role: OrganizerRole; custom: Permission[] } | null>(null)
  /** Both actions end what the co-host is doing now, so they ask first. */
  const [ending, setEnding] = useState<{ who: Organizer; remove: boolean } | null>(null)
  const base = `/rooms/${room.code}/cohosts`

  async function run<T>(call: Promise<Outcome<{ data: T }>>): Promise<T | null> {
    setBusy(true)
    const result = await call
    setBusy(false)
    if (result.ok) return result.data
    toast({ tone: 'stop', title: result.detail ?? rejection(result.code).title, text: rejection(result.code).next })
    return null
  }
  const showLink = (who: string, answer: { token: string } | null) => {
    // After the #, so the browser never sends the token to a server or writes it in a log.
    if (answer) setLink({ name: who, url: `${location.origin}/cohost/${room.code}#${answer.token}` })
    return !!answer
  }

  const newLink = async (who: Organizer) => showLink(who.name, await run(request<{ token: string }>('POST', `${base}/${who.id}/invitation`)))

  const invite = async (e: FormEvent) => {
    e.preventDefault()
    const answer = await run(request<{ token: string }>('POST', base, { name, role, permissions: chosen(role, custom) }))
    if (showLink(name.trim(), answer)) setName('')
  }

  return (
    <div className="stack">
      {link && (
        <Notice tone="go" role="status" title={`Send this link to ${link.name}`} actions={<><OneTimeLink url={link.url} label="Copy invite link" /><Button size="sm" variant="quiet" onClick={() => setLink(null)}>Done</Button></>}>
          It works once, within 24 hours, and can’t be shown again.
        </Notice>
      )}
      <ul className="organizers">
        <li>
          <strong>You</strong> <span className="tag">Host</span>
          <p className="small muted">Everything, including finishing the event.</p>
        </li>
        {room.organizers.map((o) => (
          <li key={o.id}>
            <div className="row row--between">
              <span>
                <strong>{o.name}</strong> <span className="tag">{ROLE_LABEL[o.role]}</span>
              </span>
              <span className="small muted">{status(o)}</span>
            </div>
            {editing?.id === o.id ? (
              <form
                className="stack"
                onSubmit={async (e) => {
                  e.preventDefault()
                  const result = await run(request('PUT', `${base}/${o.id}`, { role: editing.role, permissions: chosen(editing.role, editing.custom) }).then((r) => (r.ok ? { ok: true as const, data: true } : r)))
                  if (result) setEditing(null)
                }}
              >
                <RoleFields role={editing.role} custom={editing.custom} onRole={(next) => setEditing({ ...editing, role: next })} onCustom={(next) => setEditing({ ...editing, custom: next })} />
                <div className="row">
                  <Button size="sm" type="submit" variant="primary" disabled={busy || !chosen(editing.role, editing.custom).length}>Save</Button>
                  <Button size="sm" variant="quiet" onClick={() => setEditing(null)}>Cancel</Button>
                </div>
              </form>
            ) : (
              <>
                <p className="small muted">{o.permissions.map((p) => PERMISSION_LABEL[p]).join(' · ')}</p>
                <div className="row row--wrap">
                  <Button size="sm" disabled={busy} onClick={() => setEditing({ id: o.id, role: o.role, custom: o.permissions })}>Permissions</Button>
                  <Button size="sm" disabled={busy} onClick={() => (o.accepted ? setEnding({ who: o, remove: false }) : void newLink(o))}>New link</Button>
                  <Button size="sm" variant="danger" disabled={busy} onClick={() => setEnding({ who: o, remove: true })}>Remove</Button>
                </div>
              </>
            )}
          </li>
        ))}
      </ul>
      <Dialog title={ending?.remove ? `Remove ${ending.who.name}?` : `New link for ${ending?.who.name}?`} open={!!ending} onClose={() => setEnding(null)}>
        <p>{ending?.remove ? 'They lose access at once. What they have already judged stays.' : 'The device they use now is signed out, and the new link lets one device in.'}</p>
        <div className="dialog__foot">
          <Button onClick={() => setEnding(null)}>Cancel</Button>
          <Button
            variant="danger"
            onClick={() => {
              const { who, remove } = ending!
              setEnding(null)
              void (remove ? run(request('DELETE', `${base}/${who.id}`)) : newLink(who))
            }}
          >
            {ending?.remove ? 'Remove co-host' : 'Make a new link'}
          </Button>
        </div>
      </Dialog>
      <form className="stack" onSubmit={invite}>
        <h3>Invite a co-organiser</h3>
        <Field label="Their name">{(p) => <input {...p} className="input input--sm" value={name} minLength={2} maxLength={24} required onChange={(e) => setName(e.target.value)} />}</Field>
        <RoleFields role={role} custom={custom} onRole={setRole} onCustom={setCustom} />
        <div>
          <Button size="sm" type="submit" variant="primary" disabled={busy || name.trim().length < 2 || !chosen(role, custom).length}>Create invite link</Button>
        </div>
      </form>
    </div>
  )
}
