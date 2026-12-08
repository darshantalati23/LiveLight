/**
 * The projector. Sized entirely in container units, so the same component is
 * the full screen and the host's preview of it.
 */
import { Brand, Qr, SignalBar } from '../../components/ui'
import type { Tone } from '../../components/ui'
import {
  activeParticipants,
  activeStage,
  buzzLabel,
  connectedCount,
  contestantName,
  featuredBuzz,
  formatClock,
  isTeamEvent,
  MODE_LABEL,
  questionLabel,
  scoresHidden,
  signed,
  standings,
  timerRemaining,
} from '../../domain/selectors'
import type { Room, SceneId } from '../../domain/types'
import './display.css'

export type AutoScene = SceneId | 'armed' | 'winner' | 'paused' | 'outcome'

export const SCENES: { id: SceneId; label: string; note: string }[] = [
  { id: 'auto', label: 'Follow the game', note: 'Buzzer, countdown and winner appear by themselves' },
  { id: 'welcome', label: 'Welcome', note: 'Event title' },
  { id: 'join', label: 'Join code', note: 'QR and room code' },
  { id: 'lobby', label: 'Who’s in', note: 'Names as they arrive' },
  { id: 'stage', label: 'Stage title', note: 'Current stage and mode' },
  { id: 'leaderboard', label: 'Leaderboard', note: 'Top eight' },
  { id: 'intermission', label: 'Intermission', note: 'With your announcement' },
  { id: 'hidden', label: 'Scores hidden', note: 'Suspense card' },
  { id: 'podium', label: 'Podium', note: 'Top three' },
  { id: 'completed', label: 'Closing card', note: 'Thank you' },
]

export function resolveScene(room: Room): AutoScene {
  if (room.display.scene !== 'auto') return room.display.scene
  if (room.phase === 'finished') return 'podium'
  if (room.paused) return 'paused'
  if (room.phase === 'lobby') return 'join'
  if (room.phase === 'armed' || room.phase === 'capturing') return 'armed'
  if (activeStage(room).status === 'completed') return 'stage'
  if (room.phase === 'answering') return 'winner'
  if (room.phase === 'resolved') return 'outcome'
  return 'stage'
}

function Board({ room, limit }: { room: Room; limit: number }) {
  const rows = standings(room)
  return (
    <ol className="pj-board">
      {rows.slice(0, limit).map((r) => (
        <li key={r.contestantId}>
          <span className="pj-board__rank">{r.tied ? '=' : ''}{r.rank}</span>
          <span className="pj-board__name">{r.name}</span>
          <span className="pj-board__score">{r.score}</span>
        </li>
      ))}
      {rows.length > limit && <li className="pj-board__more">and {rows.length - limit} more</li>}
    </ol>
  )
}

export function DisplayScreen({ room, now, scene = resolveScene(room) }: { room: Room; now: number; scene?: AutoScene }) {
  const stage = activeStage(room)
  const buzz = featuredBuzz(room)
  const timed = !!room.timer && (scene === 'armed' || scene === 'winner' || scene === 'paused')
  const remaining = timerRemaining(room, now)
  const progress = timed ? remaining / room.timer!.totalMs : 1
  const hideScores = scoresHidden(room)

  const tone: Tone =
    scene === 'armed' ? 'go' : scene === 'winner' || scene === 'paused' ? 'hold' : scene === 'outcome' ? (room.round.outcome === 'correct' || room.round.outcome === 'partial' ? 'go' : room.round.outcome === 'incorrect' ? 'stop' : 'ink') : 'off'

  const question = room.round.practice ? 'Practice round' : `Question ${room.round.question}`
  const hiddenCard = (
    <div className="pj-center">
      <h1 className="pj-title">Scores are hidden</h1>
      <p className="pj-sub">They’ll be revealed soon.</p>
    </div>
  )
  let body

  switch (scene) {
    case 'welcome':
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">Welcome to</p>
          <h1 className="pj-title">{room.config.name}</h1>
        </div>
      )
      break
    case 'join':
      body = (
        <div className="pj-join">
          <div>
            <p className="pj-eyebrow">Join on your phone</p>
            <p className="pj-url">{location.host}/join</p>
            <p className="pj-code code">{room.code}</p>
            <p className="pj-sub">
              <strong>{activeParticipants(room).length}</strong> joined
              {room.locked && ' · entries closed'}
            </p>
          </div>
          <Qr code={room.code} size="52cqh" />
        </div>
      )
      break
    case 'lobby': {
      const people = isTeamEvent(room) ? room.teams.map((t) => ({ id: t.id, label: `${t.name} (${activeParticipants(room).filter((p) => p.teamId === t.id).length})` })) : activeParticipants(room).map((p) => ({ id: p.id, label: p.name }))
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">{connectedCount(room)} ready to play</p>
          <ul className="pj-names">
            {people.slice(0, 36).map((p) => (
              <li key={p.id}>{p.label}</li>
            ))}
            {people.length > 36 && <li>+{people.length - 36} more</li>}
          </ul>
          {people.length === 0 && <p className="pj-sub">Names appear here as people join.</p>}
        </div>
      )
      break
    }
    case 'stage':
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">{MODE_LABEL[stage.mode]}</p>
          <h1 className="pj-title">{stage.name}</h1>
          <p className="pj-sub">{stage.status === 'completed' ? 'Stage complete' : room.startedAt ? questionLabel(room.round.question, stage.questions) : `${stage.questions} questions`}</p>
        </div>
      )
      break
    case 'armed':
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">{question}{room.round.attempt > 1 && ` · reopened`}</p>
          {timed ? <p className="pj-count">{formatClock(remaining)}</p> : <h1 className="pj-huge pj-go">Buzz</h1>}
          <p className="pj-sub">{room.phase === 'capturing' ? 'Collecting buzzes' : timed ? 'Buzzers are open' : 'Buzzers open'}</p>
        </div>
      )
      break
    case 'winner': {
      const who = buzz ? buzzLabel(room, buzz) : null
      body = who ? (
        <div className="pj-center pj-reveal" key={buzz!.participantId}>
          <p className="pj-eyebrow">{question} · {(buzz?.position ?? 1) > 1 ? 'Next in line' : 'first to buzz'}</p>
          <h1 className="pj-winner">{who.team ?? who.name}</h1>
          {who.team && <p className="pj-sub">{who.name}</p>}
          {timed && <p className="pj-sub num">{formatClock(remaining)} to answer</p>}
        </div>
      ) : (
        <div className="pj-center"><h1 className="pj-title">{question}</h1></div>
      )
      break
    }
    case 'outcome': {
      const won = buzz && (buzz.state === 'correct' || buzz.state === 'partial')
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">{question}</p>
          <h1 className="pj-winner">{won ? buzzLabel(room, buzz).team ?? contestantName(room, buzz.contestantId) : { incorrect: 'Not correct', void: 'Attempt voided', unanswered: 'No buzz', correct: 'Correct', partial: 'Part marks', pass: 'Passed', exhausted: 'Queue exhausted' }[room.round.outcome ?? 'unanswered']}</h1>
          {won && <p className="pj-sub">{buzz.state === 'correct' ? 'Correct' : 'Part marks'} {!hideScores && buzz.points ? signed(buzz.points) : ''}</p>}
        </div>
      )
      break
    }
    case 'paused':
      body = (
        <div className="pj-center">
          <h1 className="pj-title">Paused</h1>
          <p className="pj-sub">{room.display.announcement || 'We’ll be right back.'}</p>
        </div>
      )
      break
    case 'leaderboard':
      body = hideScores ? hiddenCard : (
        <div className="pj-list">
          <h2>{room.stages.length > 1 ? `Overall after ${stage.name}` : 'Leaderboard'}</h2>
          <Board room={room} limit={8} />
        </div>
      )
      break
    case 'intermission':
      body = (
        <div className="pj-center">
          <p className="pj-eyebrow">Intermission</p>
          <h1 className="pj-title">{room.display.announcement || 'Back shortly'}</h1>
        </div>
      )
      break
    case 'hidden':
      body = (
        <div className="pj-center">
          <h1 className="pj-title">Scores are hidden</h1>
          <p className="pj-sub">Revealed after this round.</p>
        </div>
      )
      break
    case 'podium': {
      const top = standings(room).filter((r) => r.rank <= 3).slice(0, 4)
      body = hideScores ? hiddenCard : (
        <div className="pj-list">
          <h2>{room.phase === 'finished' ? 'Final result' : 'Top three'}</h2>
          <ol className="pj-podium">
            {top.map((r) => (
              <li key={r.contestantId} data-rank={r.rank}>
                <span className="pj-podium__name">{r.name}</span>
                <span className="pj-podium__score">{r.score}</span>
                <span className="pj-podium__plinth">{r.tied ? '=' : ''}{r.rank}</span>
              </li>
            ))}
          </ol>
        </div>
      )
      break
    }
    default:
      body = (
        <div className="pj-center">
          <h1 className="pj-title">Thank you for playing</h1>
          <p className="pj-sub">{room.config.name}</p>
        </div>
      )
  }

  return (
    <div className="pj on-desk" data-scene={scene}>
      <div className="pj__frame">
        <SignalBar tone={tone} progress={progress} segments={32} height="2.6cqh" />
        <header className="pj__head">
          <span>{scene === 'welcome' ? '' : room.config.name}</span>
          <span>{scene === 'join' ? '' : <>Join: <span className="code">{room.code}</span></>}</span>
        </header>
        <div className="pj__body" aria-live="polite">{body}</div>
        <footer className="pj__foot">
          <Brand to={null} />
          {room.sample && <span>Demonstration data</span>}
        </footer>
      </div>
    </div>
  )
}
