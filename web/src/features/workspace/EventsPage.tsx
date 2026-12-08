/** "Your events" in the live app: the account's events, then rooms only this browser can host. */
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { useToast } from '../../components/Toasts'
import { Button, buttonClass, Dialog, Empty, Notice, Segmented, Status } from '../../components/ui'
import { describeRejection, rejection } from '../../domain/messages'
import { MODE_LABEL } from '../../domain/selectors'
import type { HostedRoom } from '../../services/competitionService'
import { request, useAccount, useLoad } from '../../services/live/api'
import type { OwnedRoom, RoomSetup, Template } from '../../services/live/api'
import './workspace.css'

const STATUS = {
  lobby: { tone: 'wait', label: 'Not started', action: 'Open lobby' },
  live: { tone: 'ready', label: 'Live', action: 'Resume' },
  finished: { tone: 'idle', label: 'Finished', action: 'Results' },
  suspended: { tone: 'bad', label: 'Suspended', action: 'Open' },
} as const

const day = (at: number) => new Date(at).toLocaleDateString([], { day: 'numeric', month: 'short', year: 'numeric' })

export function EventsPage() {
  const account = useAccount()
  useTitle('Your events')
  return (
    <Shell>
      <div className="row row--between row--wrap">
        <h1>Your events</h1>
        <Link className={buttonClass({ variant: 'go' })} to="/create">New competition</Link>
      </div>
      {account?.me ? (
        <OwnedEvents days={account.ownerRetentionDays} />
      ) : (
        <p className="muted workspace__account">
          <Link to="/account" state={{ from: '/workspace' }}>Sign in</Link> to see events saved in an account, or <Link to="/recover">recover one with its key</Link>.
        </p>
      )}
      <BrowserEvents signedIn={!!account?.me} days={account?.guestRetentionDays ?? 30} />
    </Shell>
  )
}

function OwnedEvents({ days }: { days: number }) {
  const navigate = useNavigate()
  const toast = useToast()
  const [status, setStatus] = useState<'' | OwnedRoom['status']>('')
  const [query, setQuery] = useState('')
  const [page, setPage] = useState(0)
  const [deleting, setDeleting] = useState<OwnedRoom | null>(null)
  const { data, failure, reload } = useLoad<{ rooms: OwnedRoom[]; total: number; pageSize: number }>(`/account/rooms?${new URLSearchParams({ status, q: query, page: String(page) })}`)
  const templates = useLoad<Template[]>('/account/templates')

  const problem = (result: { code: Parameters<typeof rejection>[0]; detail?: string }) => toast({ tone: 'stop', title: result.detail ?? rejection(result.code).title, text: rejection(result.code).next })
  const open = async (code: string) => {
    const result = await request('POST', `/account/rooms/${code}/host-session`)
    if (result.ok) void navigate(`/host/${code}`)
    else problem(result)
  }
  const saveTemplate = async (room: OwnedRoom) => {
    const setup = await request<RoomSetup>('GET', `/rooms/${room.code}/setup`)
    const result = setup.ok ? await request('POST', '/account/templates', { name: room.name, config: setup.data }) : setup
    if (!result.ok) return problem(result)
    toast({ tone: 'go', title: 'Template saved' })
    templates.reload()
  }
  const pages = data ? Math.max(1, Math.ceil(data.total / data.pageSize)) : 1

  return (
    <>
      <div className="row row--wrap workspace__account">
        <Segmented
          label="Filter events"
          value={status}
          onChange={(v) => { setStatus(v); setPage(0) }}
          options={[{ value: '', label: 'All' }, { value: 'lobby', label: 'Upcoming' }, { value: 'live', label: 'Live' }, { value: 'finished', label: 'Finished' }, { value: 'suspended', label: 'Suspended' }]}
        />
        <input className="input input--sm workspace__search" type="search" aria-label="Search your events" placeholder="Name or code" value={query} maxLength={60} onChange={(e) => { setQuery(e.target.value); setPage(0) }} />
      </div>
      {failure && <Notice tone="stop" role="alert" title={rejection(failure.code).title} actions={<Button size="sm" onClick={reload}>Try again</Button>}>Your events are not lost.</Notice>}
      {!data && !failure && <p role="status">Loading…</p>}
      {data && data.total === 0 && (
        <Empty title={status || query ? 'Nothing matches' : 'No events yet'} actions={<Link className={buttonClass()} to="/create">Create one</Link>}>
          {status || query ? 'Try another filter or search.' : `Events you create while signed in appear here. Each is kept for ${days} days after its last change.`}
        </Empty>
      )}
      {data && data.total > 0 && (
        <>
          <div className="table-wrap">
            <table className="table workspace__table">
              <thead>
                <tr><th>Event</th><th>Created</th><th className="r">Players</th><th>Status</th><th><span className="sr-only">Actions</span></th></tr>
              </thead>
              <tbody>
                {data.rooms.map((r) => (
                  <tr key={r.code}>
                    <td>
                      <strong>{r.name}</strong>
                      <div className="muted small"><span className="code">{r.code}</span> · {r.stages > 1 ? `${r.stages} stages` : MODE_LABEL[r.mode]} · {r.participation === 'team' ? 'Teams' : 'Individuals'}</div>
                    </td>
                    <td className="num" title={`Deleted after ${day(r.expiresAt)}`}>{day(r.createdAt)}</td>
                    <td className="r">{r.players}<span className="workspace__unit"> players</span></td>
                    <td><Status tone={STATUS[r.status].tone}>{STATUS[r.status].label}</Status></td>
                    <td>
                      <div className="workspace__actions">
                        <Button size="sm" variant="primary" aria-label={`${STATUS[r.status].action} ${r.name}`} onClick={() => void open(r.code)}>{STATUS[r.status].action}</Button>
                        {r.status !== 'lobby' && <Link className={buttonClass({ size: 'sm' })} to={`/reports/${r.code}`} aria-label={`Report for ${r.name}`}>Report</Link>}
                        <Link className={buttonClass({ size: 'sm', variant: 'quiet' })} to={`/create?from=${r.code}`} aria-label={`Duplicate ${r.name}`}>Duplicate</Link>
                        <Button size="sm" variant="quiet" aria-label={`Save as template: ${r.name}`} onClick={() => void saveTemplate(r)}>Save as template</Button>
                        {(r.status === 'lobby' || r.status === 'finished') && <Button size="sm" variant="quiet" aria-label={`Delete… ${r.name}`} onClick={() => setDeleting(r)}>Delete…</Button>}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {pages > 1 && (
            <div className="row workspace__pages">
              <Button size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</Button>
              <span className="small muted num">Page {page + 1} of {pages}</span>
              <Button size="sm" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>Older</Button>
            </div>
          )}
        </>
      )}

      <section className="section">
        <h2>Templates</h2>
        {templates.failure && <p role="alert">{describeRejection(templates.failure.code)}</p>}
        {templates.data?.length === 0 && <p className="muted">Save an event as a template to reuse its rules, teams and stages. Players and scores are never copied.</p>}
        <ul>
          {templates.data?.map((t) => (
            <li key={t.id} className="workspace__template">
              <span className="grow">
                <strong>{t.name}</strong>
                <span className="muted small"> · {t.config.stages.length === 1 ? '1 stage' : `${t.config.stages.length} stages`}, {t.config.participation === 'team' ? 'teams' : 'individuals'}</span>
              </span>
              <Link className={buttonClass({ size: 'sm' })} to={`/create?template=${t.id}`} aria-label={`Use template ${t.name}`}>Use or edit</Link>
              <Button
                size="sm"
                variant="quiet"
                aria-label={`Delete template ${t.name}`}
                onClick={async () => {
                  const result = await request('DELETE', `/account/templates/${t.id}`)
                  if (!result.ok) problem(result)
                  templates.reload()
                }}
              >
                Delete
              </Button>
            </li>
          ))}
        </ul>
      </section>

      <Dialog title="Delete this event?" open={!!deleting} onClose={() => setDeleting(null)}>
        <p>“{deleting?.name}” and its players, answers and scores are deleted for good. Download anything you need first.</p>
        <div className="dialog__foot">
          <Button onClick={() => setDeleting(null)}>Keep it</Button>
          <Button
            variant="danger"
            onClick={async () => {
              const result = await request('DELETE', `/account/rooms/${deleting!.code}`)
              setDeleting(null)
              if (!result.ok) problem(result)
              reload()
            }}
          >
            Delete event
          </Button>
        </div>
      </Dialog>
    </>
  )
}

/** Guest rooms. Their only link to anyone is a cookie in this browser. */
function BrowserEvents({ signedIn, days }: { signedIn: boolean; days: number }) {
  const { data, failure, reload } = useLoad<HostedRoom[]>('/hosted-rooms')
  const toast = useToast()
  const rooms = (data ?? []).filter((r) => !r.owned).sort((a, b) => b.createdAt - a.createdAt)
  return (
    <section className="section">
      <h2>Only in this browser</h2>
      {failure && <Notice tone="stop" role="alert" title={rejection(failure.code).title} actions={<Button size="sm" onClick={reload}>Try again</Button>}>Your events are not lost.</Notice>}
      {data && rooms.length === 0 && <p className="muted">Events created without an account appear here. They are kept for {days} days after the last change.</p>}
      {rooms.map((r) => (
        <div key={r.code} className="workspace__template">
          <span className="grow">
            <strong>{r.name}</strong>
            <span className="muted small"> · <span className="code">{r.code}</span> · {day(r.createdAt)} · {STATUS[r.status].label}</span>
          </span>
          {signedIn && (
            <Button
              size="sm"
              onClick={async () => {
                const result = await request('POST', `/rooms/${r.code}/owner`)
                if (result.ok) location.reload()
                else toast({ tone: 'stop', title: result.detail ?? rejection(result.code).title })
              }}
            >
              Save to my account
            </Button>
          )}
          <Link className={buttonClass({ size: 'sm', variant: 'primary' })} to={`/host/${r.code}`}>{STATUS[r.status].action}</Link>
        </div>
      ))}
    </section>
  )
}
