/** The secondary region: everything a host checks without leaving the desk. */
import { useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { Button, buttonClass, Check, CopyButton, Dialog, Field, Notice, Segmented, StandingsList } from '../../components/ui'
import { Scaled } from '../../components/Scaled'
import {
  activeStage,
  contestantIds,
  contestantName,
  formatClock,
  isTeamEvent,
  lastUndoable,
  MODE_LABEL,
  reversedIds,
  signed,
  standings,
} from '../../domain/selectors'
import type { BuzzMode, OrganizerRole, Permission, ScoreEntry, Stage, TeamPolicy } from '../../domain/types'
import { makeStage } from '../../domain/engine'
import { isDemo } from '../../services/mode'
import { request } from '../../services/live/api'
import { toScore } from '../../services/live/protocol'
import type { WireScore } from '../../services/live/protocol'
import type { Outcome } from '../../services/competitionService'
import { useNow } from '../../services/hooks'
import { DisplayScreen, SCENES } from '../display/DisplayScreen'
import { useHost } from './context'

export const PERMISSION_LABEL: Record<Permission, string> = {
  rounds: 'Open, close and advance rounds',
  adjudicate: 'Judge answers',
  award: 'Award bonus points and penalties',
  correct: 'Correct and undo scores',
  participants: 'Approve and manage participants',
  teams: 'Manage teams',
  display: 'Control the big screen',
  history: 'View score history',
  settings: 'Change stages and settings',
}

export const ROLE_LABEL: Record<OrganizerRole, string> = {
  quizmaster: 'Assistant quizmaster',
  scorekeeper: 'Scorekeeper',
  assistant: 'Event assistant',
  custom: 'Custom role',
}

export const PROFILES: Record<Exclude<OrganizerRole, 'custom'>, Permission[]> = {
  quizmaster: ['rounds', 'adjudicate', 'award', 'history', 'display'],
  scorekeeper: ['adjudicate', 'award', 'correct', 'history'],
  assistant: ['participants', 'teams', 'display'],
}

export const timeOfDay = (at: number) => new Date(at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })

function AdjustDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { room, send, can } = useHost()
  const [contestantId, setContestant] = useState('')
  const [kind, setKind] = useState<'bonus' | 'penalty' | 'correction'>(can('award') ? 'bonus' : 'correction')
  // Kept as text so a half-typed "-" isn't replaced with zero.
  const [text, setText] = useState('5')
  const [note, setNote] = useState('')
  const stage = activeStage(room)
  const ids = stage.eligible ?? (room.stageBoards?.[stage.id]?.map((r) => r.contestantId) ?? contestantIds(room))
  const target = ids.includes(contestantId) ? contestantId : ids[0] || ''
  const points = Math.trunc(Number(text)) || 0
  const delta = kind === 'penalty' ? -Math.abs(points) : kind === 'bonus' ? Math.abs(points) : points
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (await send({ type: 'score.adjust', stageId: stage.id, contestantId: target, delta, action: kind, note })) {
      setNote('')
      onClose()
    }
  }
  const kinds = [
    ...(can('award') ? ([{ value: 'bonus', label: 'Bonus' }, { value: 'penalty', label: 'Penalty' }] as const) : []),
    ...(can('correct') ? ([{ value: 'correction', label: 'Correction' }] as const) : []),
  ]
  return (
    <Dialog title="Adjust a score" open={open} onClose={onClose}>
      <form className="stack" onSubmit={submit}>
        <Field label={isTeamEvent(room) ? 'Team' : 'Player'}>
          {(p) => (
            <select {...p} className="select" value={target} onChange={(e) => setContestant(e.target.value)}>
              {ids.map((id) => (
                <option key={id} value={id}>{contestantName(room, id)}</option>
              ))}
            </select>
          )}
        </Field>
        <Segmented label="Kind" value={kind} onChange={setKind} options={kinds} />
        <Field label={kind === 'correction' ? 'Points to add (use a minus to take away)' : 'Points'}>
          {(p) => <input {...p} className="input num" inputMode="text" value={text} onChange={(e) => setText(e.target.value.replace('−', '-'))} />}
        </Field>
        <Field label="Reason" hint="Kept in the history so anyone can check it later.">
          {(p) => <input {...p} className="input" value={note} maxLength={80} onChange={(e) => setNote(e.target.value)} />}
        </Field>
        <div className="dialog__foot">
          <Button onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="primary" disabled={!delta}>Record {delta ? signed(delta) : ''}</Button>
        </div>
      </form>
    </Dialog>
  )
}

/**
 * Newest first. A live desk carries only the newest entries (`room.scores`); when there are more,
 * the whole ledger is read from the server a page at a time, and read again whenever it changes,
 * so every entry, however old, can still be checked and undone.
 */
export function ScoreHistory({ limit }: { limit?: number }) {
  const { room } = useHost()
  const total = room.scoreCount ?? room.scores.length
  if (!isDemo && limit === undefined && total > room.scores.length) return <PagedScoreHistory total={total} />
  return <ScoreTable rows={[...room.scores].reverse().slice(0, limit)} />
}

const PAGE = 50

interface ScorePage {
  scores: WireScore[]
  next: number | null
}

function PagedScoreHistory({ total }: { total: number }) {
  const { room } = useHost()
  const [rows, setRows] = useState<ScoreEntry[]>([])
  const [more, setMore] = useState(false)
  const [wanted, setWanted] = useState(PAGE)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    // Pages from the newest, cursor by sequence number, until `wanted` rows: a new entry never shifts an older page.
    let current = true
    void (async () => {
      const loaded: ScoreEntry[] = []
      let before: number | null = null
      do {
        const page: Outcome<{ data: ScorePage }> = await request<ScorePage>('GET', `/rooms/${room.code}/scores?limit=100${before === null ? '' : `&before=${before}`}`)
        if (!current) return
        if (!page.ok) return setFailed(true)
        loaded.push(...page.data.scores.map((s) => toScore(s, room.activeStageId)))
        before = page.data.next
      } while (before !== null && loaded.length < wanted)
      setFailed(false)
      setRows(loaded)
      setMore(before !== null)
    })()
    return () => {
      current = false
    }
    // Read again whenever the ledger grows or an entry is undone.
  }, [room.code, room.activeStageId, total, room.undoable?.id, wanted])
  if (failed) return <p className="small muted" role="status">The full score history could not be loaded. Showing the newest {room.scores.length} of {total}.</p>
  return (
    <>
      <ScoreTable rows={rows.length ? rows : [...room.scores].reverse()} />
      {more && <Button size="sm" onClick={() => setWanted((n) => n + PAGE)}>Show older entries</Button>}
    </>
  )
}

function ScoreTable({ rows }: { rows: ScoreEntry[] }) {
  const { room, send, can } = useHost()
  const reversed = reversedIds([...rows, ...room.scores])
  if (!rows.length) return <p className="small muted">No points have changed yet.</p>
  return (
    <div className="table-wrap">
      <table className="table">
        <thead>
          <tr>
            <th>Who</th>
            <th>What</th>
            <th className="r">Points</th>
            <th>By</th>
            {!isDemo && can('correct') && <th scope="col">Correction</th>}
          </tr>
        </thead>
        <tbody>
          {rows.map((e) => (
            <tr key={e.id}>
              <td>
                {contestantName(room, e.contestantId)}
                {isTeamEvent(room) && e.participantId && <div className="small muted">{room.participants.find((p) => p.id === e.participantId)?.name}</div>}
              </td>
              <td>
                {room.stages.length > 1 && `${room.stages.find((s) => s.id === e.stageId)?.name ?? ''} · `}Q{e.question} · {e.action}
                {reversed.has(e.id) && <span className="tag"> reversed</span>}
                {e.note && <div className="muted">{e.note}</div>}
              </td>
              <td className="r">{signed(e.delta)}</td>
              <td className="muted">
                {e.by}
                <div className="num">{timeOfDay(e.at)}</div>
              </td>
              {!isDemo && can('correct') && <td>{!e.reverses && !reversed.has(e.id) && <Button size="sm" onClick={() => void send({ type: 'score.undo', entryId: e.id })}>Undo</Button>}</td>}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function ScoresPanel() {
  const { room, send, can } = useHost()
  const [scope, setScope] = useState<'all' | 'stage'>('all')
  const [selectedStage, setSelectedStage] = useState('')
  const [adjusting, setAdjusting] = useState(false)
  const stage = activeStage(room)
  const rows = standings(room, scope === 'stage' ? { stageId: selectedStage || stage.id } : {})
  const undoable = lastUndoable(room)
  const recent = [...room.log].reverse().slice(0, 5)
  return (
    <div className="stack">
      {room.stages.length > 1 && (
        <Segmented label="Standings scope" value={scope} onChange={setScope} options={[{ value: 'all', label: 'Overall' }, { value: 'stage', label: 'This stage' }]} />
      )}
      {scope === 'stage' && !isDemo && <select className="select select--sm" aria-label="Standings stage"
        value={selectedStage} onChange={(event) => setSelectedStage(event.target.value)}>
        <option value="">Current stage</option>
        {room.stages.filter((s) => s.status === 'completed' && s.id !== stage.id).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
      </select>}
      {rows.length ? (
        <StandingsList rows={rows} cut={stage.advance || undefined} unit={isTeamEvent(room) ? 'team' : undefined} />
      ) : (
        <p className="muted small">Nobody to rank yet.</p>
      )}
      <div className="row row--wrap">
        {(can('award') || can('correct')) && <Button size="sm" onClick={() => setAdjusting(true)}>Adjust score</Button>}
        {can('correct') && (
          <Button size="sm" icon="undo" disabled={!undoable} onClick={() => void send({ type: 'score.undo', entryId: undoable?.id })}>Undo last</Button>
        )}
      </div>
      {room.config.leaderboard === 'hidden' && <p className="small muted">Players can’t see scores until the end.</p>}
      {can('history') && (
        <details>
          <summary>Score history ({room.scoreCount ?? room.scores.length})</summary>
          <ScoreHistory />
        </details>
      )}
      <div>
        <h3 className="eyebrow">Just now</h3>
        <ul className="activity">
          {recent.map((l) => (
            <li key={l.seq}>
              <span className="num muted">{timeOfDay(l.at)}</span> {l.text}
              {l.by !== 'Host' && l.kind === 'judge' && <span className="muted"> · {l.by}</span>}
            </li>
          ))}
          {!recent.length && <li className="muted">Nothing yet.</li>}
        </ul>
      </div>
      <AdjustDialog open={adjusting} onClose={() => setAdjusting(false)} />
    </div>
  )
}

export function QualifyDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { room, send, busy } = useHost()
  const stage = activeStage(room)
  const next = room.stages.find((s) => s.status === 'upcoming')
  const available = new Set(room.participants.filter((p) => p.status === 'active' || p.status === 'suspended')
    .map((p) => isTeamEvent(room) ? p.teamId : p.id))
  const rows = standings(room, { stageId: stage.id }).filter((r) => isDemo || available.has(r.contestantId))
  const cutoff = stage.advance ? rows[stage.advance - 1]?.score : undefined
  const suggested = () => rows.filter((r) => cutoff === undefined || r.score >= cutoff).map((r) => r.contestantId)
  const [chosen, setChosen] = useState<string[] | null>(null)
  const picked = chosen ?? suggested()
  const close = () => {
    setChosen(null)
    onClose()
  }
  const advance = async () => {
    if (!next) return
    if (isDemo) {
      if (await send({ type: 'stage.complete', qualifiers: picked.length === rows.length ? null : picked })) close()
    } else {
      if (stage.status !== 'completed' && !await send({ type: 'stage.close', stageId: stage.id })) return
      if (await send({ type: 'stage.advance', stageId: stage.id, nextStageId: next.id, contestantIds: picked })) close()
    }
  }
  return (
    <Dialog title={next ? `Who goes to ${next.name}?` : 'No further stages'} open={open} onClose={close}>
      {next && (
        <>
          <p className="small muted">
            Ranked by points in {stage.name}. {stage.advance ? `Top ${stage.advance} are ticked; ties at the line are all included.` : 'Everyone is ticked; untick anyone who is out.'}
          </p>
          <div className="qualify">
            {rows.map((r) => (
              <Check
                key={r.contestantId}
                label={`${r.tied ? '=' : ''}${r.rank}. ${r.name} · ${r.score}`}
                checked={picked.includes(r.contestantId)}
                onChange={(on) => setChosen(on ? [...picked, r.contestantId] : picked.filter((id) => id !== r.contestantId))}
              />
            ))}
          </div>
          <div className="dialog__foot">
            <Button onClick={close}>Not yet</Button>
            <Button
              variant="go"
              disabled={!picked.length || busy}
              onClick={() => void advance()}
            >
              Advance {picked.length} and start {next.name}
            </Button>
          </div>
        </>
      )}
    </Dialog>
  )
}

function LiveStageForm({ stage, team }: { stage: Stage; team: boolean }) {
  const { send, busy } = useHost()
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = event.currentTarget
    const fields = new FormData(form)
    const value = (key: string) => String(fields.get(key) ?? '')
    void send({ type: 'stage.save', stage: {
      ...stage, name: value('name'), mode: value('mode') as BuzzMode, questions: Number(value('questions')),
      teamPolicy: team ? value('policy') as TeamPolicy : 'any', captureWindowMs: Number(value('capture')),
      scoring: { correct: Number(value('correct')), incorrect: Number(value('incorrect')), partial: Number(value('partial')) },
      advance: Number(value('qualifiers')),
    } }).then((ok) => { if (ok && !stage.id) form.reset() })
  }
  return <form className="stages__fields" onSubmit={submit}>
    <label>Stage name<input className="input input--sm" name="name" defaultValue={stage.name} maxLength={60} required /></label>
    <label>Mode<select className="select select--sm" name="mode" defaultValue={stage.mode}>
      {Object.entries(MODE_LABEL).map(([mode, label]) => <option key={mode} value={mode}>{label}</option>)}
    </select></label>
    {team && <label>Who may buzz<select className="select select--sm" name="policy" defaultValue={stage.teamPolicy ?? 'any'}>
      <option value="any">Any member</option><option value="captain">Captain</option><option value="selected">Selected player</option>
    </select></label>}
    {([
      ['Questions', 'questions', stage.questions, 1, 100],
      ['Capture window (ms)', 'capture', stage.captureWindowMs ?? 750, 100, 5000],
      ['Suggested qualifiers', 'qualifiers', stage.advance, 0, 500],
      ['Correct points', 'correct', stage.scoring.correct, 0, 10000],
      ['Wrong points', 'incorrect', stage.scoring.incorrect, -10000, 0],
      ['Partial points', 'partial', stage.scoring.partial, 0, 10000],
    ] as const).map(([label, key, value, min, max]) => <label key={key}>{label}
      <input className="input input--sm num" name={key} type="number" defaultValue={value} min={min} max={max} required />
    </label>)}
    <Button type="submit" size="sm" disabled={busy}>{stage.id ? 'Save stage' : 'Add stage'}</Button>
  </form>
}

/** Saves on blur or Enter, so a server round trip never fights the typist. */
function CommitNumber({ value, onCommit }: { value: number; onCommit: (n: number) => void }) {
  return (
    <input
      key={value}
      className="input input--sm num"
      inputMode="text"
      defaultValue={value}
      onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()}
      onBlur={(e) => {
        const next = Math.trunc(Number(e.target.value))
        if (e.target.value.trim() && Number.isFinite(next) && next !== value) onCommit(next)
        else e.target.value = String(value)
      }}
    />
  )
}

export function StagesPanel({ onStageEnd }: { onStageEnd: () => void }) {
  const { room, send, can } = useHost()
  const [name, setName] = useState('')
  const editable = can('settings')
  const words = { upcoming: 'Upcoming', active: 'Active', completed: 'Completed' }
  if (!isDemo) return <div className="stack">
    <ol className="stages">
      {room.stages.map((s) => <li key={s.id} data-status={s.status}>
        <details>
          <summary><span className="grow">{s.name}</span><span className="tag">{words[s.status]}</span></summary>
          {editable && s.status === 'upcoming' ? <LiveStageForm stage={s} team={isTeamEvent(room)} /> :
            <p className="small muted">{MODE_LABEL[s.mode]} · {s.questions} planned · {signed(s.scoring.correct)} / {signed(s.scoring.incorrect)}</p>}
        </details>
      </li>)}
    </ol>
    {editable && room.startedAt && room.stages.some((s) => s.status === 'upcoming') &&
      <Button disabled={room.paused || ['armed', 'capturing', 'answering'].includes(room.phase)}
        onClick={onStageEnd}>{activeStage(room).status === 'completed' ? 'Choose qualifiers' : 'End this stage and choose qualifiers'}</Button>}
    {editable && room.stages.length < 20 && <details><summary>New stage</summary><LiveStageForm stage={makeStage('', '')} team={isTeamEvent(room)} /></details>}
  </div>
  return (
    <div className="stack">
      <ol className="stages">
        {room.stages.map((s, i) => {
          const locked = s.status === 'upcoming' && i > 0 && room.stages[i - 1].status !== 'completed' && room.stages[i - 1].advance > 0
          return (
            <li key={s.id} data-status={s.status}>
              <details open={s.status === 'active'}>
                <summary>
                  <span className="grow">
                    {i + 1}. {s.name}
                  </span>
                  <span className="tag">{locked ? 'Locked until qualifiers' : words[s.status]}</span>
                </summary>
                {editable && s.status !== 'completed' ? (
                  <div className="stages__fields">
                    <label>
                      Mode
                      <select className="select select--sm" value={s.mode} onChange={(e) => void send({ type: 'stage.update', id: s.id, patch: { mode: e.target.value as BuzzMode } })}>
                        {Object.entries(MODE_LABEL).map(([value, label]) => (
                          <option key={value} value={value}>{label}</option>
                        ))}
                      </select>
                    </label>
                    {([['Questions', 'questions', 1], ['Advance (0 = all)', 'advance', 0]] as const).map(([label, field, min]) => (
                      <label key={field}>
                        {label}
                        <CommitNumber value={s[field]} onCommit={(n) => void send({ type: 'stage.update', id: s.id, patch: { [field]: Math.max(min, n) } })} />
                      </label>
                    ))}
                    {(['correct', 'incorrect', 'partial'] as const).map((field) => (
                      <label key={field}>
                        {{ correct: 'Correct', incorrect: 'Wrong (≤ 0)', partial: 'Partial' }[field]}
                        <CommitNumber
                          value={s.scoring[field]}
                          onCommit={(n) => void send({ type: 'stage.update', id: s.id, patch: { scoring: { ...s.scoring, [field]: field === 'incorrect' ? -Math.abs(n) : Math.abs(n) } } })}
                        />
                      </label>
                    ))}
                    {s.status === 'upcoming' && room.stages.length > 1 && (
                      <Button size="sm" variant="danger" onClick={() => void send({ type: 'stage.remove', id: s.id })}>Remove stage</Button>
                    )}
                  </div>
                ) : (
                  <p className="small muted">
                    {MODE_LABEL[s.mode]} · {s.questions} questions · {signed(s.scoring.correct)} / {signed(s.scoring.incorrect)}
                  </p>
                )}
                {s.eligible && <p className="small">Open to: {s.eligible.map((id) => contestantName(room, id)).join(', ')}</p>}
              </details>
            </li>
          )
        })}
      </ol>
      {editable && (
        <>
          {room.startedAt && room.stages.some((s) => s.status === 'upcoming') && (
            <Button onClick={onStageEnd}>End this stage and choose qualifiers</Button>
          )}
          <form
            className="row"
            onSubmit={(e) => {
              e.preventDefault()
              void send({ type: 'stage.add', name, mode: 'classic' }).then((ok) => ok && setName(''))
            }}
          >
            <input className="input input--sm" aria-label="New stage name" placeholder="Tiebreaker" value={name} onChange={(e) => setName(e.target.value)} />
            <Button size="sm" type="submit" icon="plus">Add stage</Button>
          </form>
        </>
      )}
    </div>
  )
}

export function ScreenPanel() {
  const { room, send } = useHost()
  const now = useNow(!!room.timer?.endsAt, 250)
  const [announcement, setAnnouncement] = useState(room.display.announcement)
  return (
    <div className="stack">
      <div>
        <h3 className="eyebrow">What the room sees now</h3>
        <Scaled width={640} height={360} label="Preview of the big screen" className="screen-preview">
          <DisplayScreen room={room} now={now} />
        </Scaled>
      </div>
      <a className={buttonClass({ size: 'sm' })} href={`/display/${room.code}`} target="_blank" rel="noreferrer">
        Open big screen in a new window
      </a>
      <fieldset className="scenes">
        <legend className="eyebrow">Scene</legend>
        {SCENES.map((s) => (
          <label key={s.id} data-on={room.display.scene === s.id || undefined}>
            <input type="radio" name="scene" checked={room.display.scene === s.id} onChange={() => void send({ type: 'display.set', patch: { scene: s.id } })} />
            <span>
              <strong>{s.label}</strong>
              <span>{s.note}</span>
            </span>
          </label>
        ))}
      </fieldset>
      <Check label="Hide scores from the room and players" checked={room.display.hideScores} onChange={(hideScores) => void send({ type: 'display.set', patch: { hideScores } })} />
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void send({ type: 'display.set', patch: { announcement } })
        }}
      >
        <Field label="Announcement" hint="Shown on intermission and pause scenes, and to spectators.">
          {(p) => (
            <div className="row">
              <input {...p} className="input input--sm" value={announcement} maxLength={60} onChange={(e) => setAnnouncement(e.target.value)} />
              <Button size="sm" type="submit">Publish</Button>
            </div>
          )}
        </Field>
      </form>
    </div>
  )
}

export function OrganizersPanel() {
  const { room, send } = useHost()
  const [name, setName] = useState('')
  const [role, setRole] = useState<OrganizerRole>('quizmaster')
  const [custom, setCustom] = useState<Permission[]>(['adjudicate'])
  const permissions = role === 'custom' ? custom : PROFILES[role]

  const invite = async (e: FormEvent) => {
    e.preventDefault()
    const [id, token] = Array.from(crypto.getRandomValues(new Uint32Array(2)), (n) => n.toString(36))
    if (await send({ type: 'organizer.invite', organizer: { id: `m-${id}`, name: name.trim(), role, permissions, token: `${token}${id}` } })) setName('')
  }

  return (
    <div className="stack">
      <ul className="organizers">
        <li>
          <strong>You</strong> <span className="tag">Host</span>
          <p className="small muted">Everything, including finishing the event.</p>
        </li>
        {room.organizers.map((o) => (
          <li key={o.id}>
            <div className="row row--between">
              <span>
                <strong>{o.name}</strong> <span className="tag">{ROLE_LABEL[o.role]}</span>
              </span>
              <span className="small muted">{o.accepted ? 'Joined' : 'Not opened yet'}</span>
            </div>
            <p className="small muted">{o.permissions.map((p) => PERMISSION_LABEL[p]).join(' · ')}</p>
            <div className="row">
              <CopyButton text={`${location.origin}/cohost/${room.code}/${o.token}`} label="Copy invite link" />
              <a className={buttonClass({ size: 'sm', variant: 'quiet' })} href={`/cohost/${room.code}/${o.token}`} target="_blank" rel="noreferrer">Open</a>
              <Button size="sm" variant="danger" onClick={() => void send({ type: 'organizer.revoke', id: o.id })}>Revoke</Button>
            </div>
          </li>
        ))}
      </ul>
      <form className="stack" onSubmit={invite}>
        <h3>Invite a co-organiser</h3>
        <Field label="Their name">{(p) => <input {...p} className="input input--sm" value={name} maxLength={24} required onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Role">
          {(p) => (
            <select {...p} className="select select--sm" value={role} onChange={(e) => setRole(e.target.value as OrganizerRole)}>
              {Object.entries(ROLE_LABEL).map(([value, label]) => (
                <option key={value} value={value}>{label}</option>
              ))}
            </select>
          )}
        </Field>
        {role === 'custom' ? (
          <div>
            {(Object.keys(PERMISSION_LABEL) as Permission[]).map((permission) => (
              <Check key={permission} label={PERMISSION_LABEL[permission]} checked={custom.includes(permission)} onChange={(on) => setCustom(on ? [...custom, permission] : custom.filter((p) => p !== permission))} />
            ))}
          </div>
        ) : (
          <p className="small muted">Can: {permissions.map((p) => PERMISSION_LABEL[p].toLowerCase()).join(', ')}.</p>
        )}
        <div>
          <Button size="sm" type="submit" variant="primary" disabled={!name.trim() || !permissions.length}>Create invite link</Button>
        </div>
      </form>
    </div>
  )
}

/** Duration text used by results and reports. */
export const duration = (from: number | null, to: number | null) => (from && to ? formatClock(to - from) : '—')

/** The server at this desk cannot hear the others (ConnectionState.degraded). Nothing is lost, but changes made elsewhere arrive a little late. */
export function SlowNotice() {
  return (
    <Notice tone="hold" role="status" title="Live updates may lag">
      Everything you do is still saved at once. Changes made by other screens may take a second to appear here.
    </Notice>
  )
}
