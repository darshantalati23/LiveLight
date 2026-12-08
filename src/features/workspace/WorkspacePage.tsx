import { useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { Button, buttonClass, Empty, Field, Notice, Segmented, Status } from '../../components/ui'
import { activeParticipants, MODE_LABEL } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { Shell, useTitle } from '../../app/Shell'
import { service, useEvents, useStored } from '../../services/hooks'
import { normaliseCode } from '../../services/mock/mockService'
import { download, eventJson, fileSlug, standingsCsv } from './exports'
import { HistoryUnavailable, useHistoryDown } from './ReportPage'
import './workspace.css'

type Group = 'all' | 'active' | 'upcoming' | 'completed'

const groupOf = (r: Room): Exclude<Group, 'all'> => (r.status === 'finished' ? 'completed' : r.startedAt ? 'active' : 'upcoming')

export function WorkspacePage() {
  const events = useEvents()
  const down = useHistoryDown()
  const [account, setAccount] = useStored<'guest' | 'registered'>('account', 'guest')
  const [templates, setTemplates] = useStored<string[]>('templates', [])
  const [group, setGroup] = useState<Group>('all')
  useTitle('Your events')

  const registered = account === 'registered'
  // Guests see only what this browser created; the registered view includes sample history.
  const mine = events
    .filter((r) => r.status !== 'expired' && (registered || !r.sample))
    .sort((a, b) => b.createdAt - a.createdAt)
  const rows = mine.filter((r) => group === 'all' || groupOf(r) === group)
  const saved = templates.map((code) => events.find((r) => r.code === code)).filter((r): r is Room => !!r)

  return (
    <Shell>
      <div className="row row--between row--wrap">
        <h1>Your events</h1>
        <Link className={buttonClass({ variant: 'go' })} to="/create">New competition</Link>
      </div>

      <div className="workspace__account">
        <Segmented
          label="Account state (prototype)"
          value={account}
          onChange={setAccount}
          options={[
            { value: 'guest', label: 'Guest' },
            { value: 'registered', label: 'Registered (preview)' },
          ]}
        />
        <p className="small muted">
          {registered
            ? 'Sign-in isn’t built. This previews a registered host’s history and templates, using demonstration events.'
            : `Guest events live in this browser and are kept for ${service.platform().retentionDays} days after they finish. Keep each recovery key: a lost key can’t be reissued.`}
        </p>
      </div>

      {down ? (
        <HistoryUnavailable />
      ) : (
        <>
          <Segmented
            label="Filter events"
            value={group}
            onChange={setGroup}
            options={(['all', 'active', 'upcoming', 'completed'] as const).map((g) => ({
              value: g,
              label: `${g[0].toUpperCase()}${g.slice(1)} (${g === 'all' ? mine.length : mine.filter((r) => groupOf(r) === g).length})`,
            }))}
          />
          {rows.length === 0 ? (
            <div style={{ marginTop: 16 }}>
              <Empty
                title={group === 'completed' ? 'No completed events yet' : 'No events here'}
                actions={
                  <>
                    <Link className={buttonClass()} to="/create">Create one</Link>
                    <Link className={buttonClass({ variant: 'quiet' })} to="/recover">Recover with a key</Link>
                  </>
                }
              >
                {group === 'completed' ? 'Results appear here after you finish a competition.' : 'Competitions you create appear here.'}
              </Empty>
            </div>
          ) : (
            <div className="table-wrap" style={{ marginTop: 12 }}>
              <table className="table workspace__table">
                <thead>
                  <tr>
                    <th>Event</th>
                    <th>Date</th>
                    <th className="r">Players</th>
                    <th>Status</th>
                    <th><span className="sr-only">Actions</span></th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((r) => {
                    const state = groupOf(r)
                    return (
                      <tr key={r.code}>
                        <td>
                          <strong>{r.config.name}</strong>
                          <div className="muted">
                            <span className="code">{r.code}</span> · {MODE_LABEL[r.stages[0].mode]}
                          </div>
                        </td>
                        <td className="num">{new Date(r.createdAt).toLocaleDateString([], { day: 'numeric', month: 'short' })}</td>
                        <td className="r">{activeParticipants(r).length}</td>
                        <td>
                          {r.status === 'suspended' ? <Status tone="bad">Suspended</Status> : state === 'active' ? <Status tone="ready">Live</Status> : state === 'upcoming' ? <Status tone="wait">Not started</Status> : <Status tone="idle">Finished</Status>}
                        </td>
                        <td>
                          <div className="workspace__actions">
                            {state === 'completed' ? (
                              <>
                                <Link className={buttonClass({ size: 'sm' })} to={`/reports/${r.code}`}>Results</Link>
                                <Button size="sm" variant="quiet" onClick={() => download(`${fileSlug(r)}-standings.csv`, standingsCsv(r), 'text/csv')}>CSV</Button>
                                <Button size="sm" variant="quiet" onClick={() => download(`${fileSlug(r)}.json`, eventJson(r), 'application/json')}>JSON</Button>
                              </>
                            ) : (
                              <Link className={buttonClass({ size: 'sm', variant: 'primary' })} to={`/host/${r.code}`}>{state === 'active' ? 'Resume' : 'Open lobby'}</Link>
                            )}
                            <Link className={buttonClass({ size: 'sm', variant: 'quiet' })} to={`/create?from=${r.code}`}>Duplicate</Link>
                            {registered && !templates.includes(r.code) && (
                              <Button size="sm" variant="quiet" onClick={() => setTemplates([...templates, r.code])}>Save as template</Button>
                            )}
                          </div>
                        </td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          )}

          {registered && (
            <section className="section">
              <h2>Templates</h2>
              {saved.length === 0 ? (
                <p className="muted">Save an event as a template to reuse its rules, teams and stages.</p>
              ) : (
                <ul>
                  {saved.map((r) => (
                    <li key={r.code} className="workspace__template">
                      <span className="grow">
                        <strong>{r.config.name}</strong>
                        <span className="muted small"> · {r.stages.length} stage(s), {r.config.participation === 'team' ? 'teams' : 'individuals'}</span>
                      </span>
                      <Link className={buttonClass({ size: 'sm' })} to={`/create?from=${r.code}`}>Use</Link>
                      <Button size="sm" variant="quiet" onClick={() => setTemplates(templates.filter((c) => c !== r.code))}>Remove</Button>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          )}
        </>
      )}
    </Shell>
  )
}

export function RecoverPage() {
  const navigate = useNavigate()
  const [code, setCode] = useState('')
  const [key, setKey] = useState('')
  const [reason, setReason] = useState<'not-found' | 'bad-key' | 'expired' | null>(null)
  const [busy, setBusy] = useState(false)
  useTitle('Recover a guest event')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    const result = await service.recover(code, key)
    setBusy(false)
    if (result.ok) navigate(`/host/${normaliseCode(code)}`)
    else setReason(result.reason)
  }

  return (
    <Shell narrow>
      <form className="stack" onSubmit={submit} noValidate>
        <h1>Recover a guest event</h1>
        <p className="muted">You need the room code and the recovery key shown in the waiting lobby.</p>
        {reason === 'expired' && (
          <Notice tone="stop" role="alert" title="This event can’t be recovered">
            Its retention period has ended and the room has been deleted.
          </Notice>
        )}
        <Field label="Room code" error={reason === 'not-found' ? 'No event uses that code. Check it, or it may have been deleted.' : undefined}>
          {(p) => <input {...p} className="input code" value={code} autoCapitalize="characters" onChange={(e) => { setReason(null); setCode(normaliseCode(e.target.value)) }} />}
        </Field>
        <Field label="Recovery key" error={reason === 'bad-key' ? 'That key doesn’t match this room. Without the right key the room can’t be reclaimed.' : undefined}>
          {(p) => <input {...p} className="input code" value={key} autoComplete="off" placeholder="XXXX-XXXX-XXXX" onChange={(e) => { setReason(null); setKey(e.target.value.toUpperCase()) }} />}
        </Field>
        <Button type="submit" variant="primary" size="lg" disabled={busy || !code || !key}>
          {busy ? 'Checking…' : 'Recover event'}
        </Button>
        <p className="small muted">Prototype: events exist only in the browser that created them. The expired demo room is PAST7.</p>
      </form>
    </Shell>
  )
}
