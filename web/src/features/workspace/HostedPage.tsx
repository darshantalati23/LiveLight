import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { Button, buttonClass, Empty, Notice, Status } from '../../components/ui'
import { rejection } from '../../domain/messages'
import type { HostedRoom, Outcome } from '../../services/competitionService'
import { service } from '../../services/hooks'
import './workspace.css'

const STATUS = {
  lobby: { tone: 'wait', label: 'Not started', action: 'Open lobby' },
  live: { tone: 'ready', label: 'Live', action: 'Resume' },
  finished: { tone: 'idle', label: 'Finished', action: 'Results' },
} as const

/** Rooms this browser holds a host session for. There are no accounts. */
export function HostedPage() {
  const [result, setResult] = useState<Outcome<{ rooms: HostedRoom[] }> | null>(null)
  useTitle('Your events')
  const load = useCallback(async () => {
    setResult(null)
    setResult(await service.hostedRooms!())
  }, [])
  useEffect(() => void load(), [load])

  return (
    <Shell>
      <div className="row row--between row--wrap">
        <h1>Your events</h1>
        <Link className={buttonClass({ variant: 'go' })} to="/create">New competition</Link>
      </div>
      <p className="muted workspace__account">Rooms you host from this browser. They are deleted 30 days after the last change.</p>
      {!result && <p role="status">Loading…</p>}
      {result && !result.ok && (
        <Notice tone="stop" role="alert" title={rejection(result.code).title} actions={<Button size="sm" onClick={() => void load()}>Try again</Button>}>
          Your events are not lost.
        </Notice>
      )}
      {result?.ok && result.rooms.length === 0 && (
        <Empty
          title="No events in this browser"
          actions={
            <>
              <Link className={buttonClass()} to="/create">Create one</Link>
              <Link className={buttonClass({ variant: 'quiet' })} to="/recover">Recover with a key</Link>
            </>
          }
        >
          Competitions you create appear here. To bring one from another browser, use its recovery key.
        </Empty>
      )}
      {result?.ok && result.rooms.length > 0 && (
        <div className="table-wrap">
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
              {[...result.rooms].sort((a, b) => b.createdAt - a.createdAt).map((r) => (
                <tr key={r.code}>
                  <td>
                    <strong>{r.name}</strong>
                    <div className="code muted">{r.code}</div>
                  </td>
                  <td className="num">{new Date(r.createdAt).toLocaleDateString([], { day: 'numeric', month: 'short' })}</td>
                  <td className="r">{r.players}</td>
                  <td><Status tone={STATUS[r.status].tone}>{STATUS[r.status].label}</Status></td>
                  <td><Link className={buttonClass({ size: 'sm', variant: 'primary' })} to={`/host/${r.code}`}>{STATUS[r.status].action}</Link></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Shell>
  )
}
