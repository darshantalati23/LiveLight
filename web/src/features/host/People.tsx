import { useState } from 'react'
import type { FormEvent } from 'react'
import { Button, Dialog, Empty, Field, ParticipantStatusLabel } from '../../components/ui'
import { activeParticipants, connectedCount, isTeamEvent, pendingParticipants, teamById } from '../../domain/selectors'
import type { Participant, TeamPolicy } from '../../domain/types'
import { isDemo } from '../../services/mode'
import { useHost } from './context'

type Filter = 'all' | 'pending' | 'trouble' | 'unassigned'

function TeamSelect({ value, onChange, label }: { value: string | null; onChange: (teamId: string | null) => void; label: string }) {
  const { room } = useHost()
  return (
    <select className="select select--sm" aria-label={label} value={value ?? ''} onChange={(e) => onChange(e.target.value || null)}>
      <option value="">No team</option>
      {room.teams.map((t) => (
        <option key={t.id} value={t.id}>{t.name}</option>
      ))}
    </select>
  )
}

function ManageDialog({ participant, onClose }: { participant: Participant | null; onClose: () => void }) {
  const { room, send, can } = useHost()
  const [name, setName] = useState('')
  const [editing, setEditing] = useState<string | null>(null)
  const [confirmRemove, setConfirmRemove] = useState(false)
  if (participant && editing !== participant.id) {
    setEditing(participant.id)
    setName(participant.name)
    setConfirmRemove(false)
  }
  const close = () => {
    setEditing(null)
    onClose()
  }
  const rename = async (e: FormEvent) => {
    e.preventDefault()
    if (participant && (await send({ type: 'participant.rename', id: participant.id, name }))) close()
  }
  return (
    <Dialog title={participant?.name ?? ''} open={!!participant} onClose={close}>
      {participant && (
        <>
          <ParticipantStatusLabel participant={participant} />
          {can('participants') && (
            <form onSubmit={rename}>
              <Field label="Display name" hint="Change it if it’s unreadable or inappropriate.">
                {(p) => (
                  <div className="row">
                    <input {...p} className="input" value={name} maxLength={24} onChange={(e) => setName(e.target.value)} />
                    <Button type="submit" disabled={name.trim() === participant.name}>Rename</Button>
                  </div>
                )}
              </Field>
            </form>
          )}
          {isTeamEvent(room) && can('teams') && (isDemo || !room.startedAt) && (
            <Field label="Team">
              {() => <TeamSelect label="Team" value={participant.teamId} onChange={(teamId) => void send({ type: 'participant.team', ids: [participant.id], teamId })} />}
            </Field>
          )}
          {can('participants') && (
            <div className="dialog__foot">
              {confirmRemove ? (
                <>
                  <span className="small grow">They can’t rejoin from the same phone.</span>
                  <Button onClick={() => setConfirmRemove(false)}>Keep</Button>
                  <Button variant="danger" onClick={() => void send({ type: 'participant.status', ids: [participant.id], status: 'removed' }).then(close)}>Remove for good</Button>
                </>
              ) : (
                <>
                  <Button variant="danger" onClick={() => setConfirmRemove(true)}>Remove…</Button>
                  <Button onClick={() => void send({ type: 'participant.status', ids: [participant.id], status: participant.status === 'suspended' ? 'active' : 'suspended' })}>
                    {participant.status === 'suspended' ? 'Restore buzzer' : 'Suspend buzzer'}
                  </Button>
                </>
              )}
            </div>
          )}
        </>
      )}
    </Dialog>
  )
}

export function PeopleTable({ compact }: { compact?: boolean }) {
  const { room, send, can } = useHost()
  const [query, setQuery] = useState('')
  const [filter, setFilter] = useState<Filter>('all')
  const [selected, setSelected] = useState<string[]>([])
  const [managing, setManaging] = useState<string | null>(null)
  const team = isTeamEvent(room)

  const everyone = room.participants.filter((p) => p.status !== 'removed')
  const pending = pendingParticipants(room)
  const rows = everyone
    .filter((p) => p.name.toLowerCase().includes(query.trim().toLowerCase()))
    .filter((p) =>
      filter === 'pending' ? p.status === 'pending'
      : filter === 'trouble' ? p.connection !== 'connected' || p.status === 'suspended'
      : filter === 'unassigned' ? !p.teamId
      : true,
    )
    .sort((a, b) => Number(b.status === 'pending') - Number(a.status === 'pending'))
  const picked = selected.filter((id) => everyone.some((p) => p.id === id))
  const manageable = can('participants') || can('teams')
  const large = everyone.length > 8

  if (everyone.length === 0)
    return (
      <Empty title="No one has joined yet">
        Share the room code or QR. People appear here the moment they join{room.config.requireApproval && ', waiting for your approval'}.
      </Empty>
    )

  return (
    <div className="stack">
      {pending.length > 0 && can('participants') && (
        <div className="people__pending" role="status">
          <span className="grow"><strong>{pending.length}</strong> waiting for approval</span>
          <Button size="sm" variant="go" onClick={() => void send({ type: 'participant.status', ids: pending.map((p) => p.id), status: 'active' })}>
            Approve all
          </Button>
        </div>
      )}

      {(large || pending.length > 0) && (
        <div className="row row--wrap">
          <input className="input input--sm grow" type="search" aria-label="Search by name" placeholder="Search by name" value={query} onChange={(e) => setQuery(e.target.value)} />
          <select className="select select--sm people__filter" aria-label="Filter" value={filter} onChange={(e) => setFilter(e.target.value as Filter)}>
            <option value="all">Everyone ({everyone.length})</option>
            <option value="pending">Awaiting approval ({pending.length})</option>
            <option value="trouble">Needs attention</option>
            {team && <option value="unassigned">No team</option>}
          </select>
        </div>
      )}

      {picked.length > 0 && (
        <div className="people__bulk" role="toolbar" aria-label="Actions for selected">
          <strong>{picked.length} selected</strong>
          {team && can('teams') && (isDemo || !room.startedAt) && (
            <select
              className="select select--sm people__filter"
              aria-label="Move selected to team"
              value=""
              onChange={(e) => {
                void send({ type: 'participant.team', ids: picked, teamId: e.target.value || null })
                setSelected([])
              }}
            >
              <option value="" disabled>Move to team…</option>
              {room.teams.map((t) => (
                <option key={t.id} value={t.id}>{t.name}</option>
              ))}
            </select>
          )}
          {can('participants') && (
            <>
              <Button size="sm" onClick={() => void send({ type: 'participant.status', ids: picked, status: 'active' })}>Approve</Button>
              <Button size="sm" onClick={() => void send({ type: 'participant.status', ids: picked, status: 'suspended' })}>Suspend</Button>
            </>
          )}
          <Button size="sm" variant="quiet" onClick={() => setSelected([])}>Clear</Button>
        </div>
      )}

      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              {manageable && !compact && (
                <th>
                  <input
                    type="checkbox"
                    aria-label="Select all shown"
                    checked={rows.length > 0 && rows.every((p) => picked.includes(p.id))}
                    onChange={(e) => setSelected(e.target.checked ? rows.map((p) => p.id) : [])}
                  />
                </th>
              )}
              <th>Name</th>
              {team && <th>Team</th>}
              <th>Status</th>
              {!compact && <th><span className="sr-only">Actions</span></th>}
            </tr>
          </thead>
          <tbody>
            {rows.map((p) => (
              <tr key={p.id}>
                {manageable && !compact && (
                  <td>
                    <input type="checkbox" aria-label={`Select ${p.name}`} checked={picked.includes(p.id)} onChange={(e) => setSelected(e.target.checked ? [...picked, p.id] : picked.filter((id) => id !== p.id))} />
                  </td>
                )}
                <td>
                  {manageable ? (
                    <button type="button" className="people__name" onClick={() => setManaging(p.id)}>{p.name}</button>
                  ) : (
                    p.name
                  )}
                  {p.demo && <span className="tag people__demo" title="Simulated player">demo</span>}
                  {team && teamById(room, p.teamId)?.captainId === p.id && <span className="tag people__demo">captain</span>}
                </td>
                {team && (
                  <td>
                    {!compact && can('teams') && (isDemo || !room.startedAt) ? (
                      <TeamSelect label={`Team for ${p.name}`} value={p.teamId} onChange={(teamId) => void send({ type: 'participant.team', ids: [p.id], teamId })} />
                    ) : (
                      (teamById(room, p.teamId)?.name ?? '—')
                    )}
                  </td>
                )}
                <td>
                  <ParticipantStatusLabel participant={p} />
                </td>
                {!compact && (
                  <td className="r">
                    {p.status === 'pending' && can('participants') && (
                      <span className="row people__actions">
                        <Button size="sm" onClick={() => void send({ type: 'participant.status', ids: [p.id], status: 'active' })}>Approve</Button>
                        <Button size="sm" variant="danger" onClick={() => void send({ type: 'participant.status', ids: [p.id], status: 'removed' })}>Decline</Button>
                      </span>
                    )}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
        {rows.length === 0 && <p className="muted small" style={{ padding: 8 }}>Nobody matches. Clear the search or filter.</p>}
      </div>
      <ManageDialog participant={everyone.find((p) => p.id === managing) ?? null} onClose={() => setManaging(null)} />
    </div>
  )
}

export function ReadinessLine() {
  const { room } = useHost()
  const active = activeParticipants(room)
  const parts: [number, string][] = [
    [connectedCount(room), 'connected'],
    [active.filter((p) => p.ready && p.connection === 'connected').length, 'ready'],
    [active.filter((p) => p.connection === 'reconnecting').length, 'reconnecting'],
    [active.filter((p) => p.connection === 'disconnected').length, 'disconnected'],
    [pendingParticipants(room).length, 'awaiting approval'],
  ]
  return (
    <p className="readiness" role="status">
      {parts
        .filter(([n], i) => n > 0 || i < 2)
        .map(([n, label]) => (
          <span key={label}>
            <strong className="num">{n}</strong> {label}
          </span>
        ))}
    </p>
  )
}

export function TeamsManager() {
  const { room, send, can } = useHost()
  const [name, setName] = useState('')
  const editable = can('teams') && (isDemo || (!room.startedAt && !room.round.id))
  const roles = can('teams') && (isDemo || !room.round.id)
  const members = (id: string) => room.participants.filter((p) => p.status !== 'removed' && p.teamId === id)
  const unassigned = activeParticipants(room).filter((p) => !p.teamId)
  return (
    <div className="stack">
      {isDemo && can('settings') && (
        <Field label="Who may buzz">
          {(p) => (
            <select {...p} className="select select--sm" value={room.config.teamPolicy} onChange={(e) => void send({ type: 'config.update', patch: { teamPolicy: e.target.value as TeamPolicy } })}>
              <option value="any">Any team member</option>
              <option value="captain">Only the captain</option>
              <option value="selected">One member picked per round</option>
            </select>
          )}
        </Field>
      )}
      {unassigned.length > 0 && (
        <p className="small people__warn">
          Without a team, so unable to buzz: {unassigned.map((p) => p.name).join(', ')}
        </p>
      )}
      <ul className="teams">
        {room.teams.map((t) => (
          <li key={t.id}>
            <div className="row row--between">
              <h4>{t.name}</h4>
              <span className="row">
                <span className="small muted">{members(t.id).length} players</span>
                {editable && !room.participants.some((p) => p.teamId === t.id) && (
                  <Button size="sm" variant="quiet" onClick={() => void send({ type: 'team.remove', id: t.id })}>Delete</Button>
                )}
              </span>
            </div>
            <p className="small muted">{members(t.id).map((p) => p.name).join(', ') || 'No players yet'}</p>
            {editable && !isDemo && <form className="row" onSubmit={(event) => {
              event.preventDefault()
              const input = new FormData(event.currentTarget).get('name')
              if (typeof input === 'string' && input.trim() !== t.name) void send({ type: 'team.rename', id: t.id, name: input })
            }}>
              <input key={t.name} className="input input--sm" name="name" defaultValue={t.name} maxLength={24} aria-label={`Name for ${t.name}`} required />
              <Button size="sm" type="submit">Rename</Button>
            </form>}
            {roles && members(t.id).length > 0 && (
              <div className="teams__roles">
                {(['captain', ...(room.config.teamPolicy === 'selected' ? ['selected'] : [])] as const).map((role) => (
                  <label key={role} className="small">
                    {role === 'captain' ? 'Captain' : 'Buzzing now'}
                    <select
                      className="select select--sm"
                      aria-label={`${role === 'captain' ? 'Captain' : 'Selected player'} for ${t.name}`}
                      value={(role === 'captain' ? t.captainId : t.selectedId) ?? ''}
                      onChange={(e) => void send({ type: 'team.role', id: t.id, role: role as 'captain' | 'selected', participantId: e.target.value || null })}
                    >
                      <option value="">Not set</option>
                      {members(t.id).filter((p) => p.status === 'active' || p.status === 'suspended').map((p) => (
                        <option key={p.id} value={p.id}>{p.name}</option>
                      ))}
                    </select>
                  </label>
                ))}
              </div>
            )}
          </li>
        ))}
      </ul>
      {editable && (
        <form
          className="row"
          onSubmit={(e) => {
            e.preventDefault()
            if (name.trim()) void send({ type: 'team.create', name }).then((ok) => ok && setName(''))
          }}
        >
          <input className="input input--sm" aria-label="New team name" placeholder="New team name" value={name} maxLength={24} onChange={(e) => setName(e.target.value)} />
          <Button size="sm" type="submit" icon="plus">Add team</Button>
        </form>
      )}
    </div>
  )
}
