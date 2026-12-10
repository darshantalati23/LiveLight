import { useEffect, useState } from 'react'
import { Brand, Button, Dialog, Segmented } from '../../components/ui'
import { activeParticipants, activeStage, connectedCount, isTeamEvent, MODE_LABEL, pendingParticipants, questionLabel } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { isDemo } from '../../services/mode'
import { useHost } from './context'
import { CrewPanel } from './CrewPanel'
import { Desk, isTyping } from './Desk'
import { JoinDialog } from './JoinInfo'
import { OrganizersPanel, QualifyDialog, ROLE_LABEL, ScoresPanel, ScreenPanel, StagesPanel } from './panels'
import { PeopleTable, TeamsManager } from './People'

type Tab = 'scores' | 'people' | 'stages' | 'screen' | 'crew'

/** Outcome of each finished question in a stage, rebuilt from history. */
function questionOutcomes(room: Room, stageId: string) {
  const outcomes = new Map<number, 'answered' | 'missed'>()
  // A live desk holds only recent history; the server sums up the active stage instead.
  if (room.questionOutcomes && stageId === room.activeStageId) {
    for (const [question, outcome] of Object.entries(room.questionOutcomes)) outcomes.set(Number(question), outcome)
    return outcomes
  }
  for (const entry of room.log) {
    if (entry.stageId !== stageId || entry.practice) continue
    if (entry.phase === 'resolved') {
      const answered = entry.result === 'correct' || entry.result === 'partial'
      if (answered) outcomes.set(entry.question, 'answered')
      else if (!outcomes.has(entry.question)) outcomes.set(entry.question, 'missed')
    }
  }
  return outcomes
}

function Navigator() {
  const { room } = useHost()
  return (
    <nav className="console__rail" aria-label="Competition progress">
      <ol>
        {room.stages.map((s) => {
          const outcomes = questionOutcomes(room, s.id)
          const current = s.id === room.activeStageId
          const count = Math.max(s.questions, current ? room.round.question : 0)
          return (
            <li key={s.id} data-status={s.status}>
              <p className="rail__stage">{s.name}</p>
              <p className="small muted">{s.status === 'completed' ? 'Completed' : s.status === 'active' ? MODE_LABEL[s.mode] : 'Upcoming'}</p>
              {current && (
                <ol className="rail__questions">
                  {Array.from({ length: count }, (_, i) => {
                    const n = i + 1
                    const now = n === room.round.question && room.phase !== 'finished'
                    const result = outcomes.get(n)
                    return (
                      <li key={n} data-now={now || undefined} data-result={result} aria-current={now ? 'step' : undefined}>
                        <span className="num">{n}</span>
                        <span aria-hidden="true">{result === 'answered' ? '✓' : result === 'missed' ? '–' : ''}</span>
                        <span className="sr-only">{now ? 'current question' : result === 'answered' ? 'answered' : result === 'missed' ? 'not answered' : 'to come'}</span>
                      </li>
                    )
                  })}
                </ol>
              )}
            </li>
          )
        })}
      </ol>
    </nav>
  )
}

const SHORTCUTS = [
  ['A', 'Open or close the buzzer'],
  ['C', 'Correct'],
  ['X', 'Incorrect'],
  ['P', 'Partial credit'],
  ['O', 'Other points'],
  ['V', 'Void the attempt'],
  ['R', 'Reopen the same question'],
  ['N', 'Next question'],
  ['U', 'Undo last score'],
  ['T', 'Start timer'],
  ['H', 'Pause or resume'],
  ['?', 'This list'],
]

export function Console() {
  const { room, send, can, isHost, organizer } = useHost()
  const [tab, setTab] = useState<Tab>('scores')
  const [dialog, setDialog] = useState<'qr' | 'finish' | 'keys' | 'stage' | null>(null)
  const stage = activeStage(room)
  const pending = pendingParticipants(room).length

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === '?' && !isTyping(e)) setDialog('keys')
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const tabs: { value: Tab; label: string }[] = [
    { value: 'scores', label: 'Scores' },
    { value: 'people', label: pending ? `People (${pending})` : 'People' },
    ...(room.stages.length > 1 || can('settings') ? [{ value: 'stages' as const, label: 'Stages' }] : []),
    ...(can('display') ? [{ value: 'screen' as const, label: 'Screen' }] : []),
    ...(isHost ? [{ value: 'crew' as const, label: 'Crew' }] : []),
  ]

  return (
    <div className="console">
      <header className="console__bar">
        <Brand size={18} />
        <div className="console__title">
          <strong>{room.config.name}</strong>
          <span className="muted small num">
            {stage.name} · {room.round.practice ? 'Practice' : questionLabel(room.round.question, stage.questions)} · {MODE_LABEL[stage.mode]}
          </span>
        </div>
        {organizer && <span className="tag">You: {organizer.name}, {ROLE_LABEL[organizer.role]}</span>}
        <button type="button" className="console__code" onClick={() => setDialog('qr')} aria-label={`Room code ${room.code}. Show join details`}>
          <span className="code">{room.code}</span>
          <span className="small">QR</span>
        </button>
        <button type="button" className="console__count" onClick={() => setTab('people')} aria-label="Open participants">
          <strong className="num">{connectedCount(room)}/{activeParticipants(room).length}</strong>
          <span className="small muted">connected</span>
        </button>
        {can('participants') && (isDemo || !isTeamEvent(room)) && (
          <Button size="sm" className="console__lock" icon={room.locked ? 'lock' : 'unlock'} aria-pressed={room.locked} aria-label={room.locked ? 'Entries locked' : 'Entries open'} onClick={() => void send({ type: 'entries.lock', locked: !room.locked })}>
            {room.locked ? 'Locked' : 'Open entry'}
          </Button>
        )}
        <Button size="sm" variant="quiet" className="console__shortcuts" icon="keyboard" aria-label="Keyboard shortcuts" onClick={() => setDialog('keys')} />
        {isHost && room.startedAt && (
          <Button size="sm" variant="danger" className="console__finish" onClick={() => setDialog('finish')}>Finish…</Button>
        )}
      </header>

      <Navigator />
      <Desk onFinish={() => setDialog('finish')} onStageEnd={() => setDialog('stage')} />

      <aside className="console__side" aria-label="Competition details">
        <Segmented label="Detail panel" value={tab} onChange={setTab} options={tabs} />
        <div className="console__panel">
          {tab === 'scores' && <ScoresPanel />}
          {tab === 'people' && (
            <>
              <PeopleTable compact />
              {isTeamEvent(room) && (
                <>
                  <h3 style={{ margin: '24px 0 8px' }}>Teams</h3>
                  <TeamsManager />
                </>
              )}
            </>
          )}
          {tab === 'stages' && <StagesPanel onStageEnd={() => setDialog('stage')} />}
          {tab === 'screen' && <ScreenPanel />}
          {tab === 'crew' && (isDemo ? <OrganizersPanel /> : <CrewPanel />)}
        </div>
      </aside>

      <JoinDialog open={dialog === 'qr'} onClose={() => setDialog(null)} />
      <QualifyDialog open={dialog === 'stage'} onClose={() => setDialog(null)} />
      <Dialog title="Finish the competition?" open={dialog === 'finish'} onClose={() => setDialog(null)}>
        <p>The buzzer closes for good. You can still correct scores afterwards. The audience will see the final standings if score visibility is enabled.</p>
        <div className="dialog__foot">
          <Button onClick={() => setDialog(null)}>Keep playing</Button>
          <Button variant="danger" onClick={() => void send({ type: 'event.finish' }).then(() => setDialog(null))}>Finish and show results</Button>
        </div>
      </Dialog>
      <Dialog title="Keyboard shortcuts" open={dialog === 'keys'} onClose={() => setDialog(null)}>
        <table className="table">
          <tbody>
            {SHORTCUTS.map(([key, what]) => (
              <tr key={key}>
                <td className="code">{key}</td>
                <td>{what}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <p className="small muted">A shortcut presses the key you can see on the desk. They’re ignored while you’re typing or a dialog is open.</p>
      </Dialog>
    </div>
  )
}
