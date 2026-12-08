/**
 * Platform operations. A different job from hosting: investigate, limit and
 * suspend. There are deliberately no scoring or round controls anywhere here.
 */
import { useState, useSyncExternalStore } from 'react'
import type { FormEvent } from 'react'
import { NavLink, useParams } from 'react-router'
import { useToast } from '../../components/Toasts'
import { Brand, Button, Check, Dialog, Empty, Field, Status } from '../../components/ui'
import { activeParticipants, connectedCount, MODE_LABEL } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { useTitle } from '../../app/Shell'
import { useStored } from '../../services/hooks'
import { useEvents } from '../../services/mock/hooks'
import { mockService } from '../../services/mock/mockService'
import { subscribe } from '../../services/mock/store'
import './admin.css'

const SECTIONS = [
  ['', 'Overview'],
  ['rooms', 'Rooms'],
  ['abuse', 'Abuse and limits'],
  ['settings', 'Platform settings'],
  ['audit', 'Audit history'],
  ['health', 'Service health'],
] as const

interface Audit {
  at: number
  text: string
}

/** Invented incidents so the table can be evaluated. */
const ABUSE_SAMPLES = [
  { when: 'Today 09:14', code: 'FULL7', rule: 'Join attempts over the limit', detail: '41 joins from one address in a minute', action: 'Throttled' },
  { when: 'Yesterday 17:02', code: 'SHUT7', rule: 'Display-name filter', detail: '3 names rejected', action: 'Rejected' },
  { when: '2 days ago', code: 'PASS7', rule: 'Passcode guessing', detail: '12 wrong passcodes in 5 minutes', action: 'Cool-off applied' },
]

const DAY = 86_400_000

type RoomState = 'live' | 'lobby' | 'finished' | 'suspended' | 'abandoned' | 'expired'

function stateOf(r: Room): RoomState {
  if (r.status !== 'open') return r.status
  const last = r.log.at(-1)?.at ?? r.createdAt
  if (Date.now() - last > DAY) return 'abandoned'
  return r.startedAt ? 'live' : 'lobby'
}

const STATE_VIEW: Record<RoomState, { tone: 'ok' | 'wait' | 'idle' | 'bad' | 'warn'; label: string }> = {
  live: { tone: 'ok', label: 'Live' },
  lobby: { tone: 'wait', label: 'In lobby' },
  finished: { tone: 'idle', label: 'Finished' },
  suspended: { tone: 'bad', label: 'Suspended' },
  abandoned: { tone: 'warn', label: 'Abandoned' },
  expired: { tone: 'idle', label: 'Expired' },
}

function Rooms({ audit }: { audit: (text: string) => void }) {
  const events = useEvents()
  const toast = useToast()
  const [query, setQuery] = useState('')
  const [filter, setFilter] = useState<RoomState | ''>('')
  const [open, setOpen] = useState<string | null>(null)
  const [reason, setReason] = useState('')
  const room = events.find((r) => r.code === open)
  const rows = events.filter(
    (r) => (!filter || stateOf(r) === filter) && `${r.code} ${r.config.name}`.toLowerCase().includes(query.toLowerCase()),
  )

  const setSuspended = async (e: FormEvent) => {
    e.preventDefault()
    if (!room) return
    const suspended = room.status !== 'suspended'
    const result = await mockService.send(room.code, { type: 'room.suspend', suspended }, { kind: 'admin', id: 'admin', name: 'Platform admin' })
    if (result.ok) {
      audit(`${suspended ? 'Suspended' : 'Restored'} room ${room.code}${reason ? `: ${reason}` : ''}`)
      toast({ tone: 'go', title: suspended ? 'Room suspended' : 'Room restored' })
      setReason('')
      setOpen(null)
    } else toast({ tone: 'stop', title: 'The room could not be changed', text: 'It may have expired. Reload and check.' })
  }

  return (
    <>
      <h1>Rooms</h1>
      <div className="row row--wrap admin__filters">
        <input className="input input--sm" type="search" aria-label="Search rooms" placeholder="Code or name" value={query} onChange={(e) => setQuery(e.target.value)} />
        <select className="select select--sm" aria-label="Filter by state" value={filter} onChange={(e) => setFilter(e.target.value as RoomState | '')}>
          <option value="">All states</option>
          {Object.entries(STATE_VIEW).map(([value, v]) => (
            <option key={value} value={value}>{v.label}</option>
          ))}
        </select>
      </div>
      <div className="table-wrap">
        <table className="table">
          <thead>
            <tr>
              <th>Code</th>
              <th>Name</th>
              <th>State</th>
              <th className="r">Players</th>
              <th className="r">Connected</th>
              <th>Created</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.code}>
                <td className="code">{r.code}</td>
                <td>{r.config.name}</td>
                <td><Status tone={STATE_VIEW[stateOf(r)].tone}>{STATE_VIEW[stateOf(r)].label}</Status></td>
                <td className="r">{activeParticipants(r).length}</td>
                <td className="r">{r.status === 'open' ? connectedCount(r) : '—'}</td>
                <td className="num">{new Date(r.createdAt).toLocaleDateString()}</td>
                <td className="r"><Button size="sm" onClick={() => setOpen(r.code)}>Inspect</Button></td>
              </tr>
            ))}
          </tbody>
        </table>
        {rows.length === 0 && <Empty title="No rooms match">Clear the search or choose another state.</Empty>}
      </div>

      <Dialog title={room ? `${room.code} · ${room.config.name}` : ''} open={!!room} onClose={() => setOpen(null)} wide>
        {room && (
          <>
            <dl className="admin__facts">
              <div><dt>State</dt><dd>{STATE_VIEW[stateOf(room)].label}</dd></div>
              <div><dt>Mode</dt><dd>{MODE_LABEL[room.stages[0].mode]}</dd></div>
              <div><dt>Capacity</dt><dd>{room.config.capacity}</dd></div>
              <div><dt>Entry</dt><dd>{room.config.passcode ? 'Passcode protected' : 'Code only'}</dd></div>
              <div><dt>History entries</dt><dd>{room.log.length}</dd></div>
            </dl>
            <h3>Display names (for abuse review)</h3>
            <p className="small">{activeParticipants(room).map((p) => p.name).join(', ') || 'No one has joined.'}</p>
            <p className="small muted">Passcodes, recovery keys and scoring controls are not available to administrators here.</p>
            {room.status !== 'expired' && (
              <form className="stack" onSubmit={setSuspended}>
                <Field label={room.status === 'suspended' ? 'Reason for restoring' : 'Reason for suspending'} hint="Recorded in the audit history.">
                  {(p) => <input {...p} className="input" value={reason} required onChange={(e) => setReason(e.target.value)} />}
                </Field>
                <div className="dialog__foot">
                  <Button onClick={() => setOpen(null)}>Close</Button>
                  <Button type="submit" variant={room.status === 'suspended' ? 'primary' : 'danger'} disabled={!reason.trim()}>
                    {room.status === 'suspended' ? 'Restore room' : 'Suspend room'}
                  </Button>
                </div>
              </form>
            )}
          </>
        )}
      </Dialog>
    </>
  )
}

function Settings({ audit }: { audit: (text: string) => void }) {
  const platform = useSyncExternalStore(subscribe, mockService.platform)
  const [draft, setDraft] = useState(platform)
  const toast = useToast()
  const changed = JSON.stringify(draft) !== JSON.stringify(platform)
  const save = (e: FormEvent) => {
    e.preventDefault()
    mockService.setPlatform(draft)
    audit(`Settings changed: maintenance ${draft.maintenance ? 'on' : 'off'}, capacity ${draft.maxCapacity}, retention ${draft.retentionDays} days`)
    toast({ tone: 'go', title: 'Settings saved' })
  }
  return (
    <form className="stack admin__form" onSubmit={save}>
      <h1>Platform settings</h1>
      <Check label="Maintenance mode" hint="Blocks creating new events. Running events continue." checked={draft.maintenance} onChange={(maintenance) => setDraft({ ...draft, maintenance })} />
      <Field label="Maximum room capacity">
        {(p) => <input {...p} className="input num" type="number" min={2} value={draft.maxCapacity} onChange={(e) => setDraft({ ...draft, maxCapacity: Number(e.target.value) })} />}
      </Field>
      <Field label="Keep finished events for (days)" hint="After this, history is deleted and can’t be recovered.">
        {(p) => <input {...p} className="input num" type="number" min={1} value={draft.retentionDays} onChange={(e) => setDraft({ ...draft, retentionDays: Number(e.target.value) })} />}
      </Field>
      <h3>Feature availability</h3>
      <Check
        label="Spectator view"
        hint="Switching it off closes every audience view."
        checked={draft.features.spectators}
        onChange={(spectators) => setDraft({ ...draft, features: { spectators } })}
      />
      <div>
        <Button type="submit" variant="primary" disabled={!changed}>Save changes</Button>
      </div>
    </form>
  )
}

export function AdminPage() {
  const section = useParams().section ?? ''
  const events = useEvents()
  const platform = useSyncExternalStore(subscribe, mockService.platform)
  const [log, setLog] = useStored<Audit[]>('admin-audit', [])
  const audit = (text: string) => setLog((l) => [{ at: Date.now(), text }, ...l].slice(0, 100))
  useTitle('Platform console')

  const count = (state: RoomState) => events.filter((r) => stateOf(r) === state).length
  const connected = events.filter((r) => r.status === 'open').reduce((n, r) => n + connectedCount(r), 0)

  return (
    <div className="admin">
      <header className="admin__bar on-desk">
        <Brand to="/admin" size={17} />
        <strong>Platform console</strong>
        <span className="grow" />
        <span className="demo-flag">Simulated: no sign-in, data from this browser</span>
      </header>
      <nav className="admin__nav" aria-label="Platform console">
        {SECTIONS.map(([path, label]) => (
          <NavLink key={path} to={path ? `/admin/${path}` : '/admin'} end>
            {label}
          </NavLink>
        ))}
      </nav>
      <main className="admin__main">
        {platform.maintenance && <p className="admin__maintenance" role="status">Maintenance mode is on. New events can’t be created.</p>}

        {section === '' && (
          <>
            <h1>Overview</h1>
            <dl className="admin__summary">
              <div><dt>Live competitions</dt><dd>{count('live')}</dd></div>
              <div><dt>Rooms in lobby</dt><dd>{count('lobby')}</dd></div>
              <div><dt>Connected players</dt><dd>{connected}</dd></div>
              <div><dt>Abandoned</dt><dd>{count('abandoned')}</dd></div>
              <div><dt>Suspended</dt><dd>{count('suspended')}</dd></div>
              <div><dt>Finished, retained</dt><dd>{count('finished')}</dd></div>
            </dl>
            <h2>Needs attention</h2>
            {count('suspended') + count('abandoned') === 0 ? (
              <p className="muted">Nothing is suspended or abandoned.</p>
            ) : (
              <ul className="activity">
                {events.filter((r) => ['suspended', 'abandoned'].includes(stateOf(r))).map((r) => (
                  <li key={r.code}>
                    <span className="code">{r.code}</span> {r.config.name} · {STATE_VIEW[stateOf(r)].label}
                  </li>
                ))}
              </ul>
            )}
          </>
        )}

        {section === 'rooms' && <Rooms audit={audit} />}
        {section === 'settings' && <Settings audit={audit} />}

        {section === 'abuse' && (
          <>
            <h1>Abuse and rate limits</h1>
            <p className="demo-flag">Sample entries. No rate limiter exists in the prototype.</p>
            <div className="table-wrap">
              <table className="table">
                <thead>
                  <tr><th>When</th><th>Room</th><th>Rule</th><th>Detail</th><th>Automatic action</th></tr>
                </thead>
                <tbody>
                  {ABUSE_SAMPLES.map((a) => (
                    <tr key={a.when}>
                      <td>{a.when}</td><td className="code">{a.code}</td><td>{a.rule}</td><td>{a.detail}</td><td>{a.action}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}

        {section === 'audit' && (
          <>
            <h1>Audit history</h1>
            {log.length === 0 ? (
              <Empty title="No administrator actions yet">Suspensions, restorations and settings changes are recorded here.</Empty>
            ) : (
              <table className="table">
                <thead><tr><th>Time</th><th>Action</th></tr></thead>
                <tbody>
                  {log.map((a) => (
                    <tr key={a.at}><td className="num">{new Date(a.at).toLocaleString()}</td><td>{a.text}</td></tr>
                  ))}
                </tbody>
              </table>
            )}
          </>
        )}

        {section === 'health' && (
          <>
            <h1>Service health</h1>
            <p className="muted">Nothing is monitored yet, so nothing is reported as healthy. Detailed monitoring belongs in Grafana once the backend exists.</p>
            <table className="table">
              <thead><tr><th>Component</th><th>Status</th><th>Source needed</th></tr></thead>
              <tbody>
                {([
                  ['REST API', 'Spring Boot actuator health'],
                  ['WebSocket gateway', 'Session count and message latency'],
                  ['Database', 'Connection pool metrics'],
                  ['Buzz arbitration latency', 'Server timing histogram'],
                  ['Error rate', 'Log aggregation'],
                ] as const).map(([component, source]) => (
                  <tr key={component}>
                    <td>{component}</td>
                    <td><Status tone="idle">Unavailable</Status></td>
                    <td className="muted">{source}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </>
        )}
      </main>
    </div>
  )
}
