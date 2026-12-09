import { useEffect, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Button, Dialog, Field, Key, Notice, SignalBar } from '../../components/ui'
import type { Tone } from '../../components/ui'
import {
  activeParticipants,
  activeStage,
  buzzLabel,
  contestantName,
  eligibleParticipants,
  featuredBuzz,
  formatClock,
  hasMoreStages,
  lastUndoable,
  signed,
  timerRemaining,
} from '../../domain/selectors'
import type { Buzz, JudgeResult, Room } from '../../domain/types'
import { isDemo } from '../../services/mode'
import { useNow } from '../../services/hooks'
import { useHost } from './context'
import { SlowNotice } from './panels'

export function deskState(room: Room): { tone: Tone; title: string; note: string } {
  const stage = activeStage(room)
  if (room.paused) return { tone: 'hold', title: 'Paused', note: 'Phones are locked and the timer is held.' }
  if (!isDemo && stage.status === 'completed')
    return { tone: 'off', title: 'Stage complete', note: hasMoreStages(room) ? 'Confirm who advances to the next stage.' : 'This stage has concluded.' }
  switch (room.phase) {
    case 'capturing':
      return { tone: 'go', title: 'Capturing buzzes', note: 'Eligible contestants can still enter the queue.' }
    case 'armed':
      return { tone: 'go', title: 'Buzzer open', note: stage.mode === 'ranked' ? 'Presses are recorded in order.' : 'The first accepted press wins.' }
    case 'answering':
      return { tone: 'hold', title: 'Answer needed', note: 'The buzzer is held. Judge the answer.' }
    case 'resolved': {
      const outcome = room.round.outcome ?? 'unanswered'
      return {
        tone: outcome === 'correct' || outcome === 'partial' ? 'go' : outcome === 'incorrect' ? 'stop' : outcome === 'void' ? 'hold' : 'off',
        title: { correct: 'Correct', partial: 'Part marks', incorrect: 'Incorrect', void: 'Attempt voided', unanswered: 'Round closed', pass: 'Passed', exhausted: 'Queue exhausted' }[outcome],
        note: outcome === 'unanswered' ? 'Nobody buzzed.' : outcome === 'exhausted' ? 'No eligible contestants remain in the queue.' : 'The buzzer is closed.',
      }
    }
    default:
      return { tone: 'off', title: 'Buzzer closed', note: 'Ask the question, then open the buzzer.' }
  }
}

function TimerReadout() {
  const { room, send, can } = useHost()
  const now = useNow(!!room.timer?.endsAt)
  const timer = room.timer
  if (!timer) return null
  const remaining = timerRemaining(room, now)
  return (
    <div className="desk__timer">
      <span className="small muted">{timer.kind === 'capture' ? 'Capture window' : timer.kind === 'question' ? 'To buzz' : 'To answer'}</span>
      <strong className="num" data-expired={remaining === 0 || undefined}>{formatClock(remaining)}</strong>
      {timer.kind !== 'capture' && can('rounds') && remaining > 0 && (
        <span className="row">
          <Button size="sm" variant="quiet" icon={timer.endsAt ? 'pause' : 'play'} aria-label={timer.endsAt ? 'Hold timer' : 'Run timer'} onClick={() => void send({ type: 'timer.toggle', held: !!timer.endsAt })} />
          <Button size="sm" variant="quiet" onClick={() => void send({ type: 'timer.add', seconds: 10 })}>+10 s</Button>
        </span>
      )}
      {remaining === 0 && <span className="small desk__timeup">Time’s up</span>}
    </div>
  )
}

function Queue({ buzzes }: { buzzes: Buzz[] }) {
  const { room } = useHost()
  const first = buzzes[0]?.offsetMs ?? 0
  const words = { answering: 'Answering', queued: 'Waiting', correct: 'Correct', incorrect: 'Incorrect', partial: 'Part marks', void: 'Voided', skipped: 'Not needed', pass: 'Passed' }
  return (
    <div className="queue">
      <h3 className="eyebrow">Order received</h3>
      <ol>
        {buzzes.map((b, i) => {
          const who = buzzLabel(room, b)
          return (
            <li key={b.participantId} data-state={b.state}>
              <span className="queue__rank num">{i + 1}</span>
              <span className="queue__name">
                {who.team ?? who.name}
                {who.team && <small>{who.name}</small>}
              </span>
              <span className="num small muted">{i === 0 ? `${(b.offsetMs / 1000).toFixed(2)} s` : `+${((b.offsetMs - first) / 1000).toFixed(2)} s`}</span>
              <span className="small">{words[b.state]}</span>
            </li>
          )
        })}
      </ol>
      <p className="small muted">{buzzes.filter((b) => b.state === 'queued').length} waiting. Positions are assigned during server arbitration.</p>
    </div>
  )
}

function Excluded() {
  const { room } = useHost()
  return (
    <>
      {room.round.excluded.length > 0 && <p className="desk__excluded">
        <strong>Already tried:</strong> {room.round.excluded.map((id) => contestantName(room, id)).join(', ')}
      </p>}
      {!!room.previousAttempts?.length && <details><summary>Previous attempts</summary><ol>
        {room.previousAttempts.map((a) => <li key={a.number}>{a.contestantId ? contestantName(room, a.contestantId) : 'No winner'} · {a.outcome.toLowerCase()}</li>)}
      </ol></details>}
    </>
  )
}

function Stage() {
  const { room } = useHost()
  const stage = activeStage(room)
  const eligible = room.eligibleCount ?? eligibleParticipants(room).length
  const total = room.config.participation === 'team' && !isDemo ? room.teams.length : activeParticipants(room).length
  const away = activeParticipants(room).filter((p) => p.connection !== 'connected').length
  const buzz = featuredBuzz(room)
  const question = room.round.practice ? 'Practice' : `Q${room.round.question}`

  if (room.phase === 'capturing') return <Queue buzzes={room.round.buzzes} />
  if (room.phase === 'ready' || room.phase === 'lobby' || room.phase === 'armed') {
    const armed = room.phase === 'armed'
    return (
      <div className="desk__idle">
        <p className="desk__question">{question}</p>
        {room.round.attempt > 1 && <p className="desk__reopen">Reopened · attempt {room.round.attempt} of the same question</p>}
        <p className="desk__eligible">
          <strong className="num">{eligible}</strong> of {total} {armed ? 'can buzz now' : 'will be able to buzz'}
        </p>
        {away > 0 && <p className="small desk__away">{away} not connected right now</p>}
        <Excluded />
        {eligible === 0 && (
          <Notice tone="hold" title="No eligible participants remain">
            Move on to the next question, or check teams and approvals under People.
          </Notice>
        )}
      </div>
    )
  }

  if (!buzz)
    return (
      <div className="desk__idle">
        <p className="desk__question">{question}</p>
        <p className="desk__eligible">No answer this time.</p>
        <Excluded />
      </div>
    )

  const who = buzzLabel(room, buzz)
  const points = buzz.points
  return (
    <div className="desk__answer" data-ranked={room.round.buzzes.length > 1 || undefined}>
      <div className="nameplate" data-state={buzz.state} key={buzz.participantId}>
        <p className="eyebrow">
          {question}
          {room.round.attempt > 1 && ` · Reopened, attempt ${room.round.attempt}`} · {room.phase === 'answering' ? (room.round.buzzes[0] === buzz ? 'First to buzz' : 'Next in line') : 'Answered by'}
        </p>
        <p className="nameplate__name">{who.team ?? who.name}</p>
        {who.team && <p className="nameplate__sub">{who.name}</p>}
        <p className="small muted num">
          {room.phase === 'answering'
            ? `Server received it ${(buzz.offsetMs / 1000).toFixed(2)} s after opening`
            : room.round.practice
              ? 'Practice: no points recorded'
              : points
                ? `${signed(points)} points${buzz.judgedBy ? ` · marked by ${buzz.judgedBy}` : ''}`
                : 'No points changed'}
        </p>
        <p className="small muted">Stage: {stage.name}</p>
      </div>
      {(stage.mode === 'ranked' || room.round.buzzes.length > 1) && <Queue buzzes={room.round.buzzes} />}
      <Excluded />
    </div>
  )
}

function CustomPoints({ open, onClose, onJudge }: { open: boolean; onClose: () => void; onJudge: (result: 'correct' | 'partial' | 'incorrect', points: number) => void }) {
  const [points, setPoints] = useState(15)
  const submit = (e: FormEvent) => {
    e.preventDefault()
    onJudge('correct', Math.abs(points))
    onClose()
  }
  return (
    <Dialog title="Score this answer" open={open} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <Field label="Points">
          {(p) => <input {...p} className="input num" type="number" value={points} autoFocus onChange={(e) => setPoints(Number(e.target.value))} />}
        </Field>
        <div className="dialog__foot">
          <Button variant="danger" onClick={() => { onJudge('incorrect', -Math.abs(points)); onClose() }}>Wrong, deduct</Button>
          <Button onClick={() => { onJudge('partial', Math.abs(points)); onClose() }}>Partly right</Button>
          <Button type="submit" variant="go">Correct, award</Button>
        </div>
      </form>
    </Dialog>
  )
}

function Deck({ onFinish, onStageEnd }: { onFinish: () => void; onStageEnd: () => void }) {
  const { room, send, can, isHost, link } = useHost()
  const [custom, setCustom] = useState(false)
  const stage = activeStage(room)
  const buzz = featuredBuzz(room)
  const undoable = lastUndoable(room)
  const offline = link !== 'online'

  const judge = (result: JudgeResult, points?: number) => {
    if (buzz) void send({ type: 'judge', roundId: room.round.id, buzzId: buzz.id, result, points, participantId: buzz.participantId, question: room.round.question, attempt: room.round.attempt })
  }

  const pauseKey = can('rounds') && room.startedAt && (
    <Key key="pause" label={room.paused ? 'Resume' : 'Pause'} hint="H" icon={room.paused ? 'play' : 'pause'} tone={room.paused ? 'go' : undefined} lead={room.paused} disabled={offline} onClick={() => void send({ type: 'event.pause', paused: !room.paused })} />
  )

  let main: ReactNode[] = []
  let aside: ReactNode[] = []

  if (room.paused) {
    main = [pauseKey]
  } else if (!isDemo && stage.status === 'completed') {
    main = [can('settings') && hasMoreStages(room) && <Key key="qualify" label="Choose qualifiers" onClick={onStageEnd} />]
  } else if (room.phase === 'ready' || room.phase === 'lobby') {
    if (can('rounds')) {
      main = [
        <Key key="arm" lead tone="go" label="Open buzzer" detail={room.round.practice || room.phase === 'lobby' ? 'Practice' : `Question ${room.round.question}`} hint="A" disabled={offline} onClick={() => void send({ type: 'round.arm', stageId: stage.id, practice: room.phase === 'lobby' })} />,
        <Key key="timer" label="Start timer" detail={`${room.config.questionSeconds || 30} s`} hint="T" icon="clock" disabled={offline} onClick={() => void send({ type: 'timer.start', kind: 'question', seconds: room.config.questionSeconds || 30 })} />,
        room.phase === 'ready' && <Key key="practice" label="Practice round" detail="No points" icon="hand" disabled={offline} onClick={() => void send({ type: 'round.arm', stageId: stage.id, practice: true })} />,
      ]
      aside = [pauseKey]
    }
  } else if (room.phase === 'armed') {
    if (can('rounds')) {
      main = [<Key key="close" lead tone="ink" label="Close buzzer" detail="No answer" hint="A" disabled={offline} onClick={() => void send({ type: 'round.close', roundId: room.round.id })} />]
      aside = [pauseKey]
    }
  } else if (room.phase === 'capturing') {
    aside = [pauseKey]
  } else if (room.phase === 'answering') {
    if (can('adjudicate')) {
      main = [
        <Key key="c" lead tone="go" icon="check" label="Correct" detail={room.round.practice ? 'Practice' : `${signed(stage.scoring.correct)} points`} hint="C" disabled={offline} onClick={() => judge('correct')} />,
        <Key key="x" tone="stop" icon="cross" label="Incorrect" detail={stage.scoring.incorrect && !room.round.practice ? `${signed(stage.scoring.incorrect)} points` : 'No penalty'} hint="X" disabled={offline} onClick={() => judge('incorrect')} />,
        <Key key="p" icon="half" label="Partial" detail={`${signed(stage.scoring.partial)} points`} hint="P" disabled={offline} onClick={() => judge('partial')} />,
        <Key key="o" label="Custom" detail="Any points" hint="O" disabled={offline} onClick={() => setCustom(true)} />,
      ]
    }
    aside = [
      can('adjudicate') && <Key key="v" icon="void" label="Void" detail="No points" hint="V" disabled={offline} onClick={() => judge('void')} />,
      !isDemo && stage.mode !== 'classic' && can('adjudicate') && <Key key="pass" label="Pass" detail="No points" disabled={offline} onClick={() => judge('pass')} />,
      pauseKey,
    ]
  } else if (room.phase === 'resolved') {
    const reopenable = (isDemo || stage.mode !== 'ranked') && room.round.outcome !== 'correct' && room.round.outcome !== 'partial'
    const reopenFirst = reopenable && stage.mode === 'rebound' && room.round.outcome !== 'unanswered'
      && (room.eligibleCount ?? eligibleParticipants(room).length) > 0
    const lastQuestion = !room.round.practice && room.round.question >= stage.questions
    if (can('rounds')) {
      const reopen = reopenable && (
        <Key key="r" icon="reopen" lead={reopenFirst} tone={reopenFirst ? 'go' : undefined} label="Reopen buzzer" detail="Same question" hint="R" disabled={offline || room.eligibleCount === 0} onClick={() => void send({ type: 'round.reopen', roundId: room.round.id })} />
      )
      const next = (
        <Key
          key="n"
          icon="next"
          lead={!reopenFirst}
          tone={reopenFirst ? undefined : 'go'}
          label={room.round.practice ? 'End practice' : 'Next question'}
          detail={room.round.practice ? 'Back to the real thing' : `Question ${room.round.question + 1}`}
          hint="N"
          disabled={offline}
          onClick={() => void send({ type: 'round.next', roundId: room.round.id })}
        />
      )
      main = reopenFirst ? [reopen, next] : [next, reopen]
      if (lastQuestion) {
        if (hasMoreStages(room) && can('settings')) main.push(<Key key="stage" label="End stage" detail="Choose who advances" onClick={onStageEnd} />)
        else if (isHost) main.push(<Key key="end" label="Finish event" detail="Last planned question" onClick={onFinish} />)
      }
    }
    aside = [
      can('correct') && undoable && <Key key="u" icon="undo" label="Undo" detail="Last score" hint="U" disabled={offline} onClick={() => void send({ type: 'score.undo', entryId: undoable.id })} />,
      pauseKey,
    ]
  }

  return (
    <div className="desk__deck">
      <div className="desk__keys">{main}</div>
      <div className="desk__keys desk__keys--aside">{aside}</div>
      {main.filter(Boolean).length === 0 && room.phase !== 'capturing' && (
        <p className="muted small">
          {room.phase === 'answering' ? 'The host or a scorer is judging this answer.' : 'Round controls are handled by someone with that permission.'}
        </p>
      )}
      <CustomPoints open={custom} onClose={() => setCustom(false)} onJudge={judge} />
    </div>
  )
}

export const isTyping = (e: KeyboardEvent) =>
  e.target instanceof Element && !!e.target.closest('input, textarea, select, [contenteditable="true"]')

/** Shortcuts press the visible key, so they can never do something hidden. */
function useShortcuts() {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || e.repeat) return
      if (isTyping(e) || document.querySelector('dialog[open]')) return
      const button = document.querySelector<HTMLButtonElement>(`.desk button[data-key="${CSS.escape(e.key.toUpperCase())}"]`)
      if (!button || button.disabled) return
      e.preventDefault()
      button.dataset.pressed = ''
      setTimeout(() => delete button.dataset.pressed, 130)
      button.click()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])
}

export function Desk({ onFinish, onStageEnd }: { onFinish: () => void; onStageEnd: () => void }) {
  const { room, link, degraded, busy } = useHost()
  const now = useNow(!!room.timer?.endsAt)
  const state = deskState(room)
  useShortcuts()

  return (
    <section className="desk" aria-label="Competition desk">
      <SignalBar tone={state.tone} progress={room.timer ? timerRemaining(room, now) / room.timer.totalMs : 1} segments={36} height={18} />
      {room.round.practice && <p className="desk__practice">Practice round. Nothing is scored.</p>}
      {link === 'online' && degraded && <SlowNotice />}
      {link !== 'online' && (
        <Notice tone="stop" role="alert" title={link === 'offline' ? 'Host connection lost' : 'Recovering room state…'}>
          {link === 'offline' ? 'Controls are paused. The room keeps its state and players see that you are away.' : 'Fetching what changed while you were away.'}
        </Notice>
      )}
      <div className="desk__state">
        <div className="grow" role="status" aria-live="polite">
          <h1>{state.title}</h1>
          <p className="muted">{state.note}</p>
        </div>
        <span className="desk__busy" role="status">{busy ? 'Sending…' : ''}</span>
        <TimerReadout />
      </div>
      <div className="desk__stage">
        <Stage />
      </div>
      <Deck onFinish={onFinish} onStageEnd={onStageEnd} />
    </section>
  )
}
