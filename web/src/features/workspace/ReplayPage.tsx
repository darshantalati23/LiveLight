import { useEffect, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { Button, buttonClass, Empty, SignalBar, StandingsList } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { standings } from '../../domain/selectors'
import type { LogEntry, Phase } from '../../domain/types'
import { Shell, useTitle } from '../../app/Shell'
import { useRoomSnapshot } from '../../services/mock/hooks'
import { normaliseCode } from '../../domain/roomCode'
import { timeOfDay } from '../host/panels'
import { HistoryUnavailable, useHistoryDown } from './ReportPage'
import './workspace.css'

const PHASE: Record<Phase, { label: string; tone: Tone }> = {
  lobby: { label: 'Waiting lobby', tone: 'off' },
  ready: { label: 'Buzzer closed', tone: 'off' },
  armed: { label: 'Buzzer open', tone: 'go' },
  capturing: { label: 'Capturing buzzes', tone: 'go' },
  answering: { label: 'Answer needed', tone: 'hold' },
  resolved: { label: 'Round closed', tone: 'ink' },
  finished: { label: 'Finished', tone: 'ink' },
}

export function ReplayPage() {
  const room = useRoomSnapshot(normaliseCode(useParams().code ?? ''))
  const down = useHistoryDown()
  const [position, setPosition] = useState(0)
  const [playing, setPlaying] = useState(false)
  const current = useRef<HTMLLIElement>(null)
  const last = Math.max(0, (room?.log.length ?? 1) - 1)
  useTitle(room ? `Replay: ${room.config.name}` : 'Replay')

  useEffect(() => {
    if (!playing) return
    if (position >= last) return setPlaying(false)
    const t = setTimeout(() => setPosition(position + 1), 650)
    return () => clearTimeout(t)
  }, [playing, position, last])

  useEffect(() => {
    current.current?.scrollIntoView({ block: 'nearest' })
  }, [position])

  if (down) return <Shell><HistoryUnavailable /></Shell>
  const entry: LogEntry | undefined = room?.log[position]
  if (!room || !entry)
    return (
      <Shell narrow>
        <Empty title="Nothing to replay" actions={<Link className={buttonClass()} to="/workspace">Your events</Link>}>
          This event has no recorded history, or it is no longer retained.
        </Empty>
      </Shell>
    )

  const stage = room.stages.find((s) => s.id === entry.stageId)
  const phase = PHASE[entry.phase]

  return (
    <Shell className="replay">
      <div className="replay__banner" role="note">
        <strong>Replay · read only</strong>
        <span>Looking back changes nothing. It does not reopen the event or any question.</span>
      </div>
      <div className="row row--between row--wrap">
        <h1>{room.config.name}</h1>
        <Link className={buttonClass({ size: 'sm' })} to={`/reports/${room.code}`}>Back to report</Link>
      </div>
      {room.sample && <p className="demo-flag">Demonstration data</p>}

      <div className="replay__controls">
        <Button size="sm" icon={playing ? 'pause' : 'play'} onClick={() => { if (position >= last) setPosition(0); setPlaying(!playing) }}>
          {playing ? 'Hold' : 'Play'}
        </Button>
        <Button size="sm" icon="back" aria-label="Previous event" disabled={position === 0} onClick={() => setPosition(position - 1)} />
        <Button size="sm" icon="next" aria-label="Next event" disabled={position === last} onClick={() => setPosition(position + 1)} />
        <input
          type="range"
          min={0}
          max={last}
          value={position}
          aria-label="Point in the event"
          aria-valuetext={`${entry.text}, ${position + 1} of ${last + 1}`}
          onChange={(e) => {
            setPlaying(false)
            setPosition(Number(e.target.value))
          }}
        />
        <span className="num small muted">{position + 1} / {last + 1}</span>
      </div>

      <div className="replay__grid">
        <section aria-live="polite">
          <SignalBar tone={phase.tone} segments={24} />
          <p className="eyebrow" style={{ marginTop: 12 }}>
            {timeOfDay(entry.at)} · {entry.phase === 'lobby' ? 'Before the start' : `${stage?.name} · Question ${entry.question}`}
            {entry.attempt > 1 && `, attempt ${entry.attempt}`}
          </p>
          <p className="replay__event">{entry.text}</p>
          <p className="muted">{phase.label} · recorded by {entry.by}</p>
          <h2 className="replay__heading">Standings at this moment</h2>
          <StandingsList rows={standings(room, { uptoSeq: entry.seq })} />
        </section>
        <section>
          <h2 className="replay__heading">Timeline</h2>
          <ol className="replay__log">
            {room.log.map((l, i) => (
              <li key={l.seq} ref={i === position ? current : undefined}>
                <button type="button" aria-current={i === position ? 'step' : undefined} onClick={() => { setPlaying(false); setPosition(i) }}>
                  <span className="num muted">{timeOfDay(l.at)}</span>
                  <span>{l.text}</span>
                </button>
              </li>
            ))}
          </ol>
        </section>
      </div>
    </Shell>
  )
}
