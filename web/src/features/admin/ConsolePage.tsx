/**
 * The real platform console. A different job from hosting: investigate, limit and
 * suspend. There are deliberately no scoring or round controls, and every number is
 * one the server has measured. Data loads when a page is opened, never on a timer.
 */
import { createContext, useContext, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Link, NavLink, useParams } from 'react-router'
import { NotFoundPage, Shell, useTitle } from '../../app/Shell'
import { useToast } from '../../components/Toasts'
import { Brand, Button, buttonClass, Check, Dialog, Empty, Field, Notice, OneTimeLink, Status } from '../../components/ui'
import { rejection } from '../../domain/messages'
import type { Failure } from '../../services/competitionService'
import { refreshAccount, request, useAccount, useLoad } from '../../services/live/api'
import { AccountPending, PostForm } from '../account/AccountPage'
import './admin.css'

const SECTIONS = [['', 'Overview'], ['rooms', 'Rooms'], ['accounts', 'Accounts'], ['settings', 'Platform settings'], ['limits', 'Limits reached'], ['audit', 'Audit history']] as const

const STATES = {
  live: { tone: 'ok', label: 'Live' },
  lobby: { tone: 'wait', label: 'In lobby' },
  finished: { tone: 'idle', label: 'Finished' },
  suspended: { tone: 'bad', label: 'Suspended' },
  abandoned: { tone: 'warn', label: 'Abandoned' },
  expired: { tone: 'idle', label: 'Being deleted' },
} as const
type State = keyof typeof STATES

interface RoomRow { code: string; name: string; state: State; players: number; connected: number; capacity: number; owned: boolean; createdAt: number; activeAt: number }
interface Overview {
  rooms: Partial<Record<State, number>>
  health: { version: string; uptimeMs: number; databaseMs: number; databaseActive: number; databaseWaiting: number; databaseMax: number; openConnections: number; memoryUsedMb: number; memoryMaxMb: number; instance: string }
  replicas: { id: string; connections: number; lastSeenMs: number }[]
  redisWorks: boolean
}
interface Settings { maintenance: boolean; guestRooms: boolean; registration: 'open' | 'invite' | 'closed'; spectators: boolean; maxCapacity: number; maxActiveRooms: number; guestRetentionDays: number; ownerRetentionDays: number }
interface AuditEntry { id: number; at: number; actor: string; action: string; roomCode: string | null; detail: string }

const when = (at: number) => new Date(at).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })

/** Opens the password prompt over whatever is on screen, so nothing typed there is lost. */
const AskPassword = createContext(() => {})

/** Says why an action failed. If the hour of administration is over, asks for the password instead. */
function useProblem() {
  const toast = useToast()
  const ask = useContext(AskPassword)
  return (failure: Failure) => (failure.code === 'CONFIRM_PASSWORD' ? ask() : toast({ tone: 'stop', title: failure.detail ?? rejection(failure.code).title, text: rejection(failure.code).next }))
}

function PasswordForm({ onDone }: { onDone: () => void }) {
  const [password, setPassword] = useState('')
  return (
    <PostForm path="/account/admin-session" body={{ password }} submit="Continue" variant="primary" onDone={onDone}>
      <Field label="Your password" hint="Asked once an hour before administration.">
        {(p) => <input {...p} className="input" type="password" required autoFocus autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />}
      </Field>
    </PostForm>
  )
}

export function ConsolePage() {
  const section = useParams().section ?? ''
  const account = useAccount()
  // Changes when the password has been confirmed, so the page below loads again.
  const [confirmed, setConfirmed] = useState(0)
  const [asking, setAsking] = useState(false)
  const toast = useToast()
  useTitle('Platform console')
  if (!account) return <AccountPending />
  if (!account.me) return <Shell narrow><Empty title="Sign in first" actions={<Link className={buttonClass({ variant: 'primary' })} to="/account" state={{ from: '/admin' }}>Sign in</Link>}>The platform console is for administrators.</Empty></Shell>
  if (!account.me.admin) return <NotFoundPage />
  return (
    <AskPassword value={() => setAsking(true)}>
    <div className="admin">
      <header className="admin__bar on-desk">
        <Brand to="/admin" size={17} />
        <strong>Platform console</strong>
        <span className="grow" />
        <Link to="/account">{account.me.name}</Link>
      </header>
      <nav className="admin__nav" aria-label="Platform console">
        {SECTIONS.map(([path, label]) => <NavLink key={path} to={path ? `/admin/${path}` : '/admin'} end>{label}</NavLink>)}
      </nav>
      <main className="admin__main" key={confirmed}>
        {account.maintenance && <p className="admin__maintenance" role="status">Maintenance mode is on. New events can’t be created.</p>}
        {section === '' && <OverviewSection onConfirmed={() => setConfirmed(confirmed + 1)} />}
        {section === 'rooms' && <Rooms onConfirmed={() => setConfirmed(confirmed + 1)} />}
        {section === 'accounts' && <Accounts />}
        {section === 'settings' && <SettingsSection onConfirmed={() => setConfirmed(confirmed + 1)} />}
        {section === 'limits' && <Limits onConfirmed={() => setConfirmed(confirmed + 1)} />}
        {section === 'audit' && <Audit onConfirmed={() => setConfirmed(confirmed + 1)} />}
      </main>
      <Dialog title="Confirm it’s you" open={asking} onClose={() => setAsking(false)}>
        <PasswordForm onDone={() => { setAsking(false); toast({ tone: 'go', title: 'Confirmed', text: 'Now do that again.' }) }} />
      </Dialog>
    </div>
    </AskPassword>
  )
}

/** Shows a page's data, or asks for the password, or says what went wrong. */
function Loaded<T>({ load, onConfirmed, children }: { load: { data: T | null; failure: Failure | null; reload: () => void }; onConfirmed: () => void; children: (data: T) => ReactNode }) {
  if (load.failure?.code === 'CONFIRM_PASSWORD') return <div className="admin__form"><PasswordForm onDone={onConfirmed} /></div>
  if (load.failure) return <Notice tone="stop" role="alert" title={rejection(load.failure.code).title} actions={<Button size="sm" onClick={load.reload}>Try again</Button>}>{rejection(load.failure.code).next}</Notice>
  return load.data ? <>{children(load.data)}</> : <p role="status">Loading…</p>
}

function OverviewSection({ onConfirmed }: { onConfirmed: () => void }) {
  const load = useLoad<Overview>('/admin/overview')
  return (
    <>
      <h1>Overview</h1>
      <Loaded load={load} onConfirmed={onConfirmed}>
        {({ rooms, health, replicas, redisWorks }) => (
          <>
            <dl className="admin__summary">
              {(Object.keys(STATES) as State[]).filter((s) => s !== 'expired').map((s) => <div key={s}><dt>{STATES[s].label}</dt><dd>{rooms[s] ?? 0}</dd></div>)}
              <div><dt>Open live screens, about</dt><dd>{replicas.reduce((n, r) => n + r.connections, 0)}</dd></div>
            </dl>
            <h2>Server replicas</h2>
            {!redisWorks && <Notice tone="hold" title="This replica cannot reach Redis">It still works and saves everything, but it cannot see the other replicas. Live screens on other replicas may lag by a second.</Notice>}
            <table className="table">
              <thead><tr><th>Replica</th><th className="r">Live screens</th></tr></thead>
              <tbody>
                {replicas.map((r) => <tr key={r.id}><td className="code">{r.id}{r.id === health.instance && ' (this page)'}</td><td className="r">{r.connections}</td></tr>)}
              </tbody>
            </table>
            <p className="small muted">Each replica reports its own count every two seconds. A replica that goes quiet for 15 seconds disappears from this list.</p>
            <h2>The replica that answered</h2>
            <table className="table">
              <tbody>
                <tr><td>Version</td><td className="code">{health.version}</td></tr>
                <tr><td>Running for</td><td>{Math.floor(health.uptimeMs / 3_600_000)} h {Math.floor(health.uptimeMs / 60_000) % 60} min</td></tr>
                <tr><td>Room count query</td><td>{health.databaseMs} ms</td></tr>
                <tr><td>Database connections in use</td><td>{health.databaseActive} of {health.databaseMax}{health.databaseWaiting > 0 && `, ${health.databaseWaiting} waiting`}</td></tr>
                <tr><td>Java memory</td><td>{health.memoryUsedMb} of {health.memoryMaxMb} MB</td></tr>
              </tbody>
            </table>
            <p className="small muted">Measured when this page loaded. <Button size="sm" variant="quiet" onClick={load.reload}>Measure again</Button></p>
          </>
        )}
      </Loaded>
    </>
  )
}

function Rooms({ onConfirmed }: { onConfirmed: () => void }) {
  const [query, setQuery] = useState('')
  const [state, setState] = useState<State | ''>('')
  const [page, setPage] = useState(0)
  const [open, setOpen] = useState<RoomRow | null>(null)
  const load = useLoad<{ rooms: RoomRow[]; total: number; pageSize: number }>(`/admin/rooms?${new URLSearchParams({ state, q: query, page: String(page) })}`)
  return (
    <>
      <h1>Rooms</h1>
      <div className="row row--wrap admin__filters">
        <input className="input input--sm" type="search" aria-label="Search rooms" placeholder="Code or name" maxLength={60} value={query} onChange={(e) => { setQuery(e.target.value); setPage(0) }} />
        <select className="select select--sm" aria-label="Filter by state" value={state} onChange={(e) => { setState(e.target.value as State | ''); setPage(0) }}>
          <option value="">All states</option>
          {Object.entries(STATES).map(([value, v]) => <option key={value} value={value}>{v.label}</option>)}
        </select>
      </div>
      <Loaded load={load} onConfirmed={onConfirmed}>
        {({ rooms, total, pageSize }) => (
          <>
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>Code</th><th>Name</th><th>State</th><th className="r">Players</th><th className="r">Connected</th><th>Created</th><th>Last change</th><th /></tr></thead>
                <tbody>
                  {rooms.map((r) => (
                    <tr key={r.code}>
                      <td className="code">{r.code}</td>
                      <td>{r.name}</td>
                      <td><Status tone={STATES[r.state].tone}>{STATES[r.state].label}</Status></td>
                      <td className="r">{r.players} / {r.capacity}</td>
                      <td className="r">{r.connected}</td>
                      <td className="num">{when(r.createdAt)}</td>
                      <td className="num">{when(r.activeAt)}</td>
                      <td className="r"><Button size="sm" onClick={() => setOpen(r)}>Inspect</Button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {rooms.length === 0 && <Empty title="No rooms match">Clear the search or choose another state.</Empty>}
            {total > pageSize && (
              <div className="row admin__pages">
                <Button size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</Button>
                <span className="num">Page {page + 1} of {Math.ceil(total / pageSize)}</span>
                <Button size="sm" disabled={(page + 1) * pageSize >= total} onClick={() => setPage(page + 1)}>Older</Button>
              </div>
            )}
          </>
        )}
      </Loaded>
      <Dialog title={open ? `${open.code} · ${open.name}` : ''} open={!!open} onClose={() => setOpen(null)} wide>
        {open && <Inspect key={open.code} room={open} onDone={() => { setOpen(null); load.reload() }} />}
      </Dialog>
    </>
  )
}

function Inspect({ room, onDone }: { room: RoomRow; onDone: () => void }) {
  const toast = useToast()
  const problem = useProblem()
  const names = useLoad<string[]>(`/admin/rooms/${room.code}/names`)
  const [reason, setReason] = useState('')
  const suspended = room.state === 'suspended'
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const result = await request('POST', `/admin/rooms/${room.code}/suspension`, { suspended: !suspended, reason })
    if (!result.ok) return problem(result)
    toast({ tone: 'go', title: suspended ? 'Room restored' : 'Room suspended' })
    onDone()
  }
  return (
    <>
      <dl className="admin__facts">
        <div><dt>State</dt><dd>{STATES[room.state].label}</dd></div>
        <div><dt>Saved to an account</dt><dd>{room.owned ? 'Yes' : 'No'}</dd></div>
        <div><dt>Players</dt><dd>{room.players}</dd></div>
      </dl>
      <h3>Display names (for abuse review)</h3>
      <p className="small">{names.data ? names.data.join(', ') || 'No one has joined.' : names.failure ? rejection(names.failure.code).title : 'Loading…'}</p>
      <p className="small muted">Suspending freezes the event, timers included. Restoring continues it. Scores can’t be changed here.</p>
      {room.state !== 'expired' && (
        <form className="stack" onSubmit={submit}>
          <Field label={suspended ? 'Reason for restoring' : 'Reason for suspending'} hint="Recorded in the audit history.">
            {(p) => <input {...p} className="input" value={reason} required maxLength={200} onChange={(e) => setReason(e.target.value)} />}
          </Field>
          <div className="dialog__foot">
            <Button type="submit" variant={suspended ? 'primary' : 'danger'} disabled={!reason.trim()}>{suspended ? 'Restore room' : 'Suspend room'}</Button>
          </div>
        </form>
      )}
    </>
  )
}

function Accounts() {
  const toast = useToast()
  const problem = useProblem()
  const [email, setEmail] = useState('')
  const [link, setLink] = useState<{ title: string; url: string } | null>(null)
  const run = async (path: string, body: object | undefined, done: (data: { code: string } | null) => void) => {
    const result = await request<{ code: string } | null>('POST', path, body)
    if (result.ok) done(result.data)
    else problem(result)
  }
  // The code goes after the #, so it is never sent to a server by opening the link.
  const show = (title: string, page: string) => (data: { code: string } | null) => setLink({ title, url: `${location.origin}/account/${page}#${data!.code}` })
  return (
    <div className="stack admin__form">
      <h1>Accounts</h1>
      {link && <Notice tone="go" role="status" title={link.title} actions={<OneTimeLink url={link.url} label="Copy link" />}>It works once, within 7 days, and can’t be shown again.</Notice>}
      <section>
        <h2>Invite an organiser</h2>
        <p>LiveLight sends no email. Make a link and pass it on yourself.</p>
        <Button variant="primary" onClick={() => void run('/admin/invitations', undefined, show('Invitation ready', 'register'))}>Make an invitation</Button>
      </section>
      <section className="stack">
        <h2>Help with an account</h2>
        <Field label="Account email">{(p) => <input {...p} className="input" type="email" value={email} maxLength={254} onChange={(e) => setEmail(e.target.value)} />}</Field>
        <div className="row row--wrap">
          <Button disabled={!email} onClick={() => void run('/admin/password-resets', { email }, show('Password reset ready', 'reset'))}>Make a password reset</Button>
          <Button variant="danger" disabled={!email} onClick={() => void run('/admin/account-state', { email, disabled: true }, () => toast({ tone: 'go', title: 'Account disabled', text: 'It has been signed out everywhere.' }))}>Disable</Button>
          <Button disabled={!email} onClick={() => void run('/admin/account-state', { email, disabled: false }, () => toast({ tone: 'go', title: 'Account enabled' }))}>Enable</Button>
        </div>
        <p className="small muted">Check that a reset really is for the account’s owner before handing it over.</p>
      </section>
    </div>
  )
}

function SettingsSection({ onConfirmed }: { onConfirmed: () => void }) {
  const load = useLoad<Settings>('/admin/settings')
  return (
    <>
      <h1>Platform settings</h1>
      <Loaded load={load} onConfirmed={onConfirmed}>{(saved) => <SettingsForm key={JSON.stringify(saved)} saved={saved} onSaved={load.reload} />}</Loaded>
    </>
  )
}

function SettingsForm({ saved, onSaved }: { saved: Settings; onSaved: () => void }) {
  const toast = useToast()
  const problem = useProblem()
  const [draft, setDraft] = useState(saved)
  const set = (patch: Partial<Settings>) => setDraft({ ...draft, ...patch })
  const number = (label: string, key: 'maxCapacity' | 'maxActiveRooms' | 'guestRetentionDays' | 'ownerRetentionDays', min: number, max: number, hint: string) => (
    <Field label={label} hint={hint}>
      {(p) => <input {...p} className="input num" type="number" required min={min} max={max} value={draft[key]} onChange={(e) => set({ [key]: Number(e.target.value) })} />}
    </Field>
  )
  const save = async (e: FormEvent) => {
    e.preventDefault()
    const result = await request('PUT', '/admin/settings', draft)
    if (!result.ok) return problem(result)
    toast({ tone: 'go', title: 'Settings saved' })
    onSaved()
    // The banner and the create page follow these settings.
    void refreshAccount()
  }
  return (
    <form className="stack admin__form" onSubmit={save}>
      <Check label="Maintenance mode" hint="No new events. Running events can finish." checked={draft.maintenance} onChange={(maintenance) => set({ maintenance })} />
      <Check label="Guest events" hint="Anyone can create an event without an account." checked={draft.guestRooms} onChange={(guestRooms) => set({ guestRooms })} />
      <Check label="Spectator view" hint="Off refuses new spectators everywhere. Big screens are not affected." checked={draft.spectators} onChange={(spectators) => set({ spectators })} />
      <Field label="New accounts">
        {(p) => (
          <select {...p} className="select" value={draft.registration} onChange={(e) => set({ registration: e.target.value as Settings['registration'] })}>
            <option value="open">Anyone can register</option>
            <option value="invite">With an invitation</option>
            <option value="closed">Closed</option>
          </select>
        )}
      </Field>
      {number('Largest room', 'maxCapacity', 2, 500, 'For new events. Existing ones keep their size.')}
      {number('Most running events', 'maxActiveRooms', 1, 100_000, 'Counts unfinished events used in the last day.')}
      {number('Keep guest events for (days)', 'guestRetentionDays', 1, 365, 'After the last change. Existing events keep their own period.')}
      {number('Keep saved events for (days)', 'ownerRetentionDays', 1, 3650, 'For events created or saved from now on.')}
      <div><Button type="submit" variant="primary" disabled={JSON.stringify(draft) === JSON.stringify(saved)}>Save changes</Button></div>
    </form>
  )
}

function Limits({ onConfirmed }: { onConfirmed: () => void }) {
  const load = useLoad<{ minute: number; action: string; count: number }[]>('/admin/limits')
  return (
    <>
      <h1>Limits reached</h1>
      <p className="muted">How often the server refused someone for trying too often, by minute. Kept in memory since the last restart. No addresses are stored.</p>
      <Loaded load={load} onConfirmed={onConfirmed}>
        {(rows) => rows.length === 0 ? <Empty title="No limit has been reached">Refusals appear here when they happen.</Empty> : (
          <table className="table">
            <thead><tr><th>Minute</th><th>Limit</th><th className="r">Refused</th></tr></thead>
            <tbody>{rows.map((r) => <tr key={`${r.minute}${r.action}`}><td className="num">{when(r.minute)}</td><td>{r.action}</td><td className="r">{r.count}</td></tr>)}</tbody>
          </table>
        )}
      </Loaded>
    </>
  )
}

function Audit({ onConfirmed }: { onConfirmed: () => void }) {
  // The last entry of each page seen, so "Newer" can go back.
  const [before, setBefore] = useState<number[]>([])
  const load = useLoad<AuditEntry[]>(`/admin/audit${before.length ? `?before=${before.at(-1)}` : ''}`)
  return (
    <>
      <h1>Audit history</h1>
      <p className="muted">Kept for a year. It can’t be edited or deleted here.</p>
      <Loaded load={load} onConfirmed={onConfirmed}>
        {(entries) => (
          <>
            <div className="table-wrap">
              <table className="table">
                <thead><tr><th>Time</th><th>Who</th><th>Action</th><th>Room</th><th>Detail</th></tr></thead>
                <tbody>{entries.map((e) => <tr key={e.id}><td className="num">{when(e.at)}</td><td>{e.actor}</td><td className="code">{e.action}</td><td className="code">{e.roomCode}</td><td>{e.detail}</td></tr>)}</tbody>
              </table>
            </div>
            {entries.length === 0 && <Empty title="No more entries">Sensitive actions are recorded here.</Empty>}
            <div className="row admin__pages">
              <Button size="sm" disabled={!before.length} onClick={() => setBefore(before.slice(0, -1))}>Newer</Button>
              <Button size="sm" disabled={!entries.length} onClick={() => setBefore([...before, entries.at(-1)!.id])}>Older</Button>
            </div>
          </>
        )}
      </Loaded>
    </>
  )
}
