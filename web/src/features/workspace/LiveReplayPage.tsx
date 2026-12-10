/**
 * Steps through a real event. The timeline loads a page at a time and only the
 * moment being looked at. Nothing here can send a command.
 */
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { Button, buttonClass, Empty, Notice, SignalBar, StandingsList } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { rejection } from '../../domain/messages'
import { normaliseCode } from '../../domain/roomCode'
import type { Phase } from '../../domain/types'
import { toStandings, useLoad } from '../../services/live/api'
import type { Moment, Timeline } from '../../services/live/api'
import { timeOfDay } from '../host/panels'
import './workspace.css'

/** The server's page size. */
const PAGE = 100

const PHASE: Record<Phase, { label: string; tone: Tone }> = {
  lobby: { label: 'Waiting lobby', tone: 'off' },
  ready: { label: 'Buzzer closed', tone: 'off' },
  armed: { label: 'Buzzer open', tone: 'go' },
  capturing: { label: 'Capturing buzzes', tone: 'go' },
  answering: { label: 'Answer needed', tone: 'hold' },
  resolved: { label: 'Round closed', tone: 'ink' },
  finished: { label: 'Finished', tone: 'ink' },
}

export function LiveReplayPage() {
  const code = normaliseCode(useParams().code ?? '')
  const [position, setPosition] = useState(0)
  const [playing, setPlaying] = useState(false)
  const [settled, setSettled] = useState<number | null>(null)
  const from = Math.floor(position / PAGE) * PAGE
  const { data: timeline, failure, loading, reload } = useLoad<Timeline>(`/rooms/${code}/timeline?from=${from}`)
  const line = timeline?.from === from ? timeline.lines[position - from] : undefined
  const { data: moment, failure: momentFailure, loading: momentLoading } = useLoad<Moment>(settled === null ? null : `/rooms/${code}/timeline/${settled}`)
  const last = Math.max(0, (timeline?.total ?? 1) - 1)
  useTitle('Replay')

  // Dragging the slider asks only for the moment it comes to rest on.
  useEffect(() => {
    if (!line) return
    const t = setTimeout(() => setSettled(line.seq), 120)
    return () => clearTimeout(t)
  }, [line])

  useEffect(() => {
    if (!playing) return
    if (position >= last) return setPlaying(false)
    const t = setTimeout(() => setPosition(position + 1), 900)
    return () => clearTimeout(t)
  }, [playing, position, last])

  if (failure)
    return (
      <Shell narrow>
        <Empty
          title={failure.code === 'UNAUTHORIZED' ? 'Replay is for the event’s organisers' : rejection(failure.code).title}
          actions={<><Link className={buttonClass()} to="/workspace">Your events</Link><Button onClick={reload}>Try again</Button></>}
        >
          {failure.code === 'UNAUTHORIZED' ? 'Open it in the browser that hosts the event, or sign in to the account it’s saved in.' : (failure.detail ?? rejection(failure.code).next)}
        </Empty>
      </Shell>
    )
  if (!timeline) return <Shell><p role="status">Loading the history…</p></Shell>
  if (timeline.total === 0) return <Shell narrow><Empty title="Nothing to replay">This event has no recorded history.</Empty></Shell>

  const go = (to: number) => {
    setPlaying(false)
    setPosition(Math.max(0, Math.min(last, to)))
  }
  const phase = line && PHASE[line.data.phase]
  const current = !!line && moment?.line.seq === line.seq && !momentLoading

  return (
    <Shell className="replay">
      <div className="replay__banner" role="note">
        <strong>Replay · read only</strong>
        <span>Looking back changes nothing. It does not reopen the event or any question.</span>
      </div>
      {!timeline.complete && (
        <Notice tone="hold" title="Partial history">
          Part of this event was played before full history was recorded. Scores at each moment are exact, but players who were removed later may be missing.
        </Notice>
      )}
      <div className="row row--between row--wrap">
        <h1>Room <span className="code">{code}</span></h1>
        <Link className={buttonClass({ size: 'sm' })} to={`/reports/${code}`}>Back to report</Link>
      </div>

      <div className="replay__controls">
        <Button size="sm" icon={playing ? 'pause' : 'play'} onClick={() => { if (position >= last) setPosition(0); setPlaying(!playing) }}>
          {playing ? 'Hold' : 'Play'}
        </Button>
        <Button size="sm" icon="back" aria-label="Previous event" disabled={position === 0} onClick={() => go(position - 1)} />
        <Button size="sm" icon="next" aria-label="Next event" disabled={position === last} onClick={() => go(position + 1)} />
        <input
          type="range"
          min={0}
          max={last}
          value={position}
          aria-label="Point in the event"
          aria-valuetext={`${line?.data.text ?? 'Loading'}, ${position + 1} of ${last + 1}`}
          onChange={(e) => go(Number(e.target.value))}
        />
        <span className="num small muted">{position + 1} / {last + 1}</span>
      </div>

      <div className="replay__grid">
        <section aria-live={playing ? 'off' : 'polite'}>
          <SignalBar tone={phase?.tone ?? 'off'} segments={24} />
          {line && phase ? (
            <>
              <p className="eyebrow" style={{ marginTop: 12 }}>
                {timeOfDay(line.at)} · {line.data.phase === 'lobby' ? 'Before the start' : `${current && moment.stage ? `${moment.stage} · ` : ''}Question ${line.data.question}`}
                {line.data.attempt > 1 && `, attempt ${line.data.attempt}`}
                {line.data.practice && ' · practice'}
              </p>
              <p className="replay__event">{line.data.text}</p>
              <p className="muted">{phase.label} · {line.data.by}</p>
            </>
          ) : (
            <p role="status">Loading…</p>
          )}
          {momentFailure && <Notice tone="stop" role="alert" title={rejection(momentFailure.code).title}>{rejection(momentFailure.code).next}</Notice>}
          {current && moment.partial && (
            <p className="small muted" role="note">Some team changes before this moment were recorded without the team, so those players are shown in today’s team.</p>
          )}
          {moment && (
            <div className="replay__moment" data-stale={!current || undefined}>
              {moment.presses.length > 0 && (
                <>
                  <h2 className="replay__heading">Buzzes on this question</h2>
                  <ol className="activity">
                    {moment.presses.map((p) => (
                      <li key={p.position}>
                        <span className="num">{p.position}.</span> {p.name}
                        {p.contestant !== p.name && ` (${p.contestant})`} <span className="muted">· {p.result ?? 'not judged yet'}</span>
                      </li>
                    ))}
                  </ol>
                </>
              )}
              <h2 className="replay__heading">Standings at this moment</h2>
              {moment.standings.length ? <StandingsList rows={toStandings(moment.standings)} /> : <p className="muted">Nobody was competing yet.</p>}
            </div>
          )}
        </section>
        <section>
          <h2 className="replay__heading">Timeline</h2>
          <ol className="replay__log" aria-busy={loading}>
            {timeline.lines.map((l, i) => (
              <li key={l.seq}>
                <button type="button" aria-current={timeline.from + i === position ? 'step' : undefined} onClick={() => go(timeline.from + i)}>
                  <span className="num muted">{timeOfDay(l.at)}</span>
                  <span>{l.data.text}</span>
                </button>
              </li>
            ))}
          </ol>
          {timeline.total > PAGE && (
            <div className="row workspace__pages">
              <Button size="sm" disabled={from === 0} onClick={() => go(from - PAGE)}>Earlier</Button>
              <span className="small muted num">{timeline.from + 1}–{timeline.from + timeline.lines.length} of {timeline.total}</span>
              <Button size="sm" disabled={from + PAGE > last} onClick={() => go(from + PAGE)}>Later</Button>
            </div>
          )}
        </section>
      </div>
    </Shell>
  )
}
