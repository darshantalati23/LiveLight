/** Read-only and deliberately not the player screen: no buzzer exists here. */
import { useParams } from 'react-router'
import { Brand, SignalBar, StandingsList, Status } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { activeStage, anyPoints, buzzLabel, featuredBuzz, hasMoreStages, isTeamEvent, MODE_LABEL, scoresHidden, standings } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { Connecting, Missing, useTitle } from '../../app/Shell'
import { useConnection } from '../../services/hooks'
import type { Link } from '../../services/competitionService'
import { normaliseCode } from '../../domain/roomCode'
import './spectate.css'

function now(room: Room): { tone: Tone; text: string } {
  const buzz = featuredBuzz(room)
  const who = buzz ? buzzLabel(room, buzz) : null
  if (room.phase === 'finished') return { tone: 'ink', text: 'The competition has finished' }
  if (room.paused) return { tone: 'hold', text: 'Paused' }
  if (room.phase === 'lobby') return { tone: 'off', text: 'Starting soon' }
  if (activeStage(room).status === 'completed') return { tone: 'off', text: `${activeStage(room).name} is complete` }
  if (room.phase === 'armed') return { tone: 'go', text: `Question ${room.round.question}: buzzers are open` }
  if (room.phase === 'capturing') return { tone: 'go', text: `Question ${room.round.question}: collecting buzzes` }
  if (room.phase === 'answering' && who) return { tone: 'hold', text: `${who.team ?? who.name} is answering` }
  if (room.phase === 'resolved' && who && buzz && (buzz.state === 'correct' || buzz.state === 'partial'))
    return { tone: 'go', text: `${who.team ?? who.name} answered question ${room.round.question}` }
  return { tone: 'off', text: `Question ${room.round.question}` }
}

export function SpectatorScreen({ room, link, slow = false }: { room: Room; link: Link; slow?: boolean }) {
  const stage = activeStage(room)
  const state = now(room)
  const finished = room.phase === 'finished'
  const rows = standings(room)

  return (
    <div className="watch">
      <header className="row row--between">
        <Brand to={null} size={16} />
        <Status tone={link === 'online' ? (slow ? 'warn' : 'ok') : link === 'recovering' ? 'warn' : 'bad'}>
          {link === 'online' ? (slow ? 'Slow updates' : 'Live') : link === 'recovering' ? 'Reconnecting' : 'Offline: showing the last update'}
        </Status>
      </header>
      <div>
        <h1>{room.config.name}</h1>
        <p className="muted">
          Spectating · {stage.name}
          {room.stages.length > 1 && ` (stage ${room.stages.indexOf(stage) + 1} of ${room.stages.length})`} · {MODE_LABEL[stage.mode]}
        </p>
      </div>
      <div className="watch__now" role="status">
        <SignalBar tone={state.tone} segments={20} />
        <p>{state.text}</p>
      </div>
      {room.display.announcement && (
        <p className="watch__announce">
          <strong>From the organisers:</strong> {room.display.announcement}
        </p>
      )}
      <section>
        <h2>{finished ? 'Final results' : 'Standings'}</h2>
        {scoresHidden(room) ? (
          <p className="muted">The organiser will reveal the scores.</p>
        ) : !anyPoints(room) && !finished ? (
          <p className="muted">No points yet. Standings appear after the first answer.</p>
        ) : (
          <StandingsList rows={rows} unit={isTeamEvent(room) ? 'team' : undefined} cut={!finished && hasMoreStages(room) ? stage.advance || undefined : undefined} />
        )}
      </section>
      {room.sample && <p className="demo-flag">Demonstration data</p>}
    </div>
  )
}

export function SpectatorPage() {
  const code = normaliseCode(useParams().code ?? '')
  const { room, link, degraded, refused } = useConnection(code, 'spectator')
  useTitle(room ? `Watching ${room.config.name}` : 'Spectate')
  if (refused === 'SPECTATORS_OFF')
    return <Missing title="Spectating is switched off">The organiser hasn’t opened this event to an audience view.</Missing>
  if (refused) return <Missing title="That event isn’t available">Check the code with the organiser.</Missing>
  if (!room) return <Connecting link={link} />
  if (room.status === 'suspended') return <Missing title="This event has been suspended">It is no longer being shown.</Missing>
  return (
    <main>
      <SpectatorScreen room={room} link={link} slow={degraded} />
    </main>
  )
}
