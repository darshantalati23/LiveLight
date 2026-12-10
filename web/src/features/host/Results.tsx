import { useState } from 'react'
import { Link } from 'react-router'
import { Brand, Button, buttonClass, SignalBar, StandingsList } from '../../components/ui'
import { activeParticipants, anyPoints, isTeamEvent, standings } from '../../domain/selectors'
import { isDemo } from '../../services/mode'
import { download, fileSlug, standingsCsv } from '../workspace/exports'
import { useHost } from './context'
import { SaveToAccount } from './Lobby'
import { duration, ScoreHistory, ScoresPanel } from './panels'

export function Results() {
  const { room, can, isHost } = useHost()
  const [editing, setEditing] = useState(false)
  const rows = standings(room)
  const winners = rows.filter((r) => r.rank === 1)
  const questions = room.judgedQuestions ?? new Set(room.log.filter((l) => l.kind === 'judge' && !l.practice).map((l) => `${l.stageId}:${l.question}`)).size

  return (
    <main className="page results">
      <div className="row row--between row--wrap">
        <Brand size={18} />
        <Link className={buttonClass({ size: 'sm', variant: 'quiet' })} to="/workspace">Your events</Link>
      </div>
      <SignalBar tone="ink" segments={36} />
      <header>
        <p className="eyebrow">Finished · {room.config.name}</p>
        <h1 className="results__winner">{!anyPoints(room) ? 'No points scored' : winners.length > 1 ? `${winners.length}-way tie` : winners[0].name}</h1>
        {anyPoints(room) && (
          <p className="results__line">
            {winners.length > 1 ? `${winners.map((w) => w.name).join(', ')} share first place` : 'Winner'} with {winners[0].score} points.
          </p>
        )}
        <p className="muted">
          {activeParticipants(room).length} players, {questions} questions judged, {duration(room.startedAt, room.finishedAt)} long.
        </p>
      </header>

      <div className="row row--wrap results__actions">
        {(isDemo || can('history')) && (
          <>
            <Link className={buttonClass({ variant: 'primary' })} to={`/reports/${room.code}`}>Full report</Link>
            <Link className={buttonClass()} to={`/replay/${room.code}`}>Replay</Link>
          </>
        )}
        <Button icon="download" onClick={() => download(`${fileSlug(room)}-standings.csv`, standingsCsv(room), 'text/csv')}>Standings CSV</Button>
        {can('display') && <a className={buttonClass()} href={`/display/${room.code}`} target="_blank" rel="noreferrer">Podium on the big screen</a>}
        {isHost && <Link className={buttonClass({ variant: 'quiet' })} to={`/create?from=${room.code}`}>Run it again</Link>}
      </div>

      {isHost && !isDemo && <SaveToAccount />}

      <section className="section">
        <h2>Final standings</h2>
        <StandingsList rows={rows} unit={isTeamEvent(room) ? 'team' : undefined} />
      </section>

      {(can('correct') || can('award')) && (
        <section className="section">
          <h2>Corrections</h2>
          <p className="muted">Spotted a scoring mistake? Corrections are added to the history; nothing is erased.</p>
          <div style={{ marginTop: 12 }}>
            {editing ? (
              <ScoresPanel />
            ) : (
              <>
                <Button onClick={() => setEditing(true)}>Correct a score</Button>
                <div style={{ marginTop: 12 }}>
                  <ScoreHistory limit={5} />
                </div>
              </>
            )}
          </div>
        </section>
      )}
    </main>
  )
}
