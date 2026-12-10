import { useEffect, useRef, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { useToast } from '../../components/Toasts'
import { Button, buttonClass, Check, Field, Notice, Segmented } from '../../components/ui'
import { DEFAULT_CONFIG, DEFAULT_SCORING, makeStage } from '../../domain/engine'
import { describeRejection } from '../../domain/messages'
import { MODE_LABEL, signed } from '../../domain/selectors'
import type { BuzzMode, EventConfig, LeaderboardVisibility, ScoringRules, TeamPolicy } from '../../domain/types'
import { Shell, useTitle } from '../../app/Shell'
import { normaliseCode } from '../../domain/roomCode'
import type { CreateEventInput, Failure } from '../../services/competitionService'
import { request, toSetup, useAccount, useLoad } from '../../services/live/api'
import type { RoomSetup, Template } from '../../services/live/api'
import { service } from '../../services/hooks'
import { isDemo } from '../../services/mode'
import './create.css'

interface StageDraft {
  name: string
  mode: BuzzMode
  questions: number
  advance: number
  /** Kept from a copied event. A stage added here uses the event's own. */
  scoring?: ScoringRules
  teamPolicy?: TeamPolicy
  captureWindowMs?: number
}

interface Draft {
  /** Only when copying: the first stage's name and qualifiers. */
  firstName?: string
  firstAdvance?: number
  advanced: boolean
  config: EventConfig
  scoring: ScoringRules
  mode: BuzzMode
  stages: StageDraft[]
  /** One entry per team, exactly as typed: commas, apostrophes and emoji are part of a name (IND-05). */
  teams: string[]
  questions: number
}

const BLANK: Draft = {
  advanced: false,
  config: DEFAULT_CONFIG,
  scoring: DEFAULT_SCORING,
  mode: 'classic',
  stages: [],
  teams: ['Team A', 'Team B', 'Team C', 'Team D'],
  questions: 10,
}

// Each build keeps its own draft.
const DRAFT_KEY = isDemo ? 'livelight:draft' : 'livelight:live-draft'

/**
 * What an unfinished form keeps across a reload, in this tab only. Never the room passcode
 * (IND-08): it lives in the form's memory until the room is created, and is gone after a reload.
 */
/** Removes the stored draft. Where storage is switched off even this throws, and nothing was kept anyway. */
function forgetDraft() {
  try {
    sessionStorage.removeItem(DRAFT_KEY)
  } catch { /* storage unavailable */ }
}

function storable(draft: Draft): Draft {
  return { ...draft, config: { ...draft.config, passcode: '' } }
}

/** A draft saved by an earlier version: team names as one comma-separated string, maybe a passcode. */
function restore(saved: Partial<Omit<Draft, 'teams'>> & { teams?: unknown }): Draft {
  // A draft from before Phase 5 held one comma-separated string. Anything else that is not text is dropped.
  const teams = typeof saved.teams === 'string' ? saved.teams.split(',').map((t) => t.trim()).filter(Boolean)
    : Array.isArray(saved.teams) ? saved.teams.filter((t): t is string => typeof t === 'string') : []
  return storable({ ...BLANK, ...saved, config: { ...BLANK.config, ...saved.config }, teams: teams.length ? teams : BLANK.teams })
}

/** Fills the form from a saved event or template. */
function fromSetup(s: RoomSetup): Draft {
  const [first, ...rest] = s.stages
  return {
    advanced: true,
    firstName: first.name,
    firstAdvance: first.qualifyCount,
    config: {
      ...DEFAULT_CONFIG, name: s.name, participation: s.participation, capacity: s.capacity, lateJoin: s.lateJoin, requireApproval: s.requireApproval,
      selfSelectTeams: s.selfSelectTeams, leaderboard: s.leaderboard, spectators: s.spectators, questionSeconds: s.questionSeconds,
      answerSeconds: s.answerSeconds, teamPolicy: first.teamPolicy, captureWindowMs: first.captureMs,
    },
    scoring: first.scoring,
    mode: first.mode,
    questions: first.questions,
    stages: rest.map((t) => ({ name: t.name, mode: t.mode, questions: t.questions, advance: t.qualifyCount, scoring: t.scoring, teamPolicy: t.teamPolicy, captureWindowMs: t.captureMs })),
    teams: s.teamNames.length ? [...s.teamNames] : BLANK.teams,
  }
}

function initialDraft(from: string | null): Draft {
  const room = from ? service.template?.(from) : null
  if (room) {
    const [first, ...rest] = room.stages
    return {
      advanced: true,
      config: { ...room.config, name: `${room.config.name.replace(/ \(sample\)$/, '')} (copy)` },
      scoring: first.scoring,
      mode: first.mode,
      questions: first.questions,
      stages: rest.map(({ name, mode, questions, advance }) => ({ name, mode, questions, advance })),
      teams: room.teams.length ? room.teams.map((t) => t.name) : BLANK.teams,
    }
  }
  let draft: Draft
  try {
    const saved = sessionStorage.getItem(DRAFT_KEY)
    if (!saved) return BLANK
    draft = restore(JSON.parse(saved))
  } catch {
    // Unreadable: nothing in it can be used, so nothing in it is kept.
    forgetDraft()
    return BLANK
  }
  try {
    // Rewrites a draft from before Phase 5 at once, so a stored passcode does not outlive this page load.
    sessionStorage.setItem(DRAFT_KEY, JSON.stringify(draft))
  } catch {
    forgetDraft()
  }
  return draft
}

const NumberInput = ({ value, onChange, min, max, step = 1, ...rest }: { value: number; onChange: (n: number) => void; min?: number; max?: number; step?: number; id?: string }) => (
  <input {...rest} className="input num create__number" type="number" inputMode="numeric" value={value} min={min} max={max} step={step} onChange={(e) => onChange(Number(e.target.value))} />
)

function Group({ title, summary, children }: { title: string; summary: string; children: ReactNode }) {
  return (
    <details className="create__group">
      <summary>
        <span>{title}</span>
        <span className="muted small">{summary}</span>
      </summary>
      <div className="create__fields">{children}</div>
    </details>
  )
}

export function CreatePage() {
  const [params] = useSearchParams()
  const from = params.get('from')
  const templateId = params.get('template')
  const setup = useLoad<RoomSetup>(!isDemo && from ? `/rooms/${normaliseCode(from)}/setup` : null)
  const templates = useLoad<Template[]>(!isDemo && templateId ? '/account/templates' : null)
  const template = templates.data?.find((t) => t.id === templateId)
  const config = from ? setup.data : template?.config
  if (isDemo || (!from && !templateId)) return <CreateForm key="blank" initial={() => initialDraft(from)} />
  if (config) return <CreateForm key={from ?? templateId} initial={() => fromSetup(config)} template={template} />
  return (
    <Shell narrow>
      {setup.failure || templates.failure || templates.data ? (
        <Notice tone="stop" role="alert" title="That setup can’t be copied" actions={<Link className={buttonClass({ size: 'sm' })} to="/workspace">Your events</Link>}>
          It may have been deleted, or you may need to sign in.
        </Notice>
      ) : (
        <p role="status">Loading…</p>
      )}
    </Shell>
  )
}

function CreateForm({ initial, template }: { initial: () => Draft; template?: Template }) {
  const navigate = useNavigate()
  const account = useAccount()
  const toast = useToast()
  const [draft, setDraft] = useState(initial)
  const [nameError, setNameError] = useState('')
  const [failure, setFailure] = useState<Failure | null>(null)
  const [sending, setSending] = useState(false)
  const [advance, setAdvance] = useState(draft.firstAdvance ?? 0)
  const nameRef = useRef<HTMLInputElement>(null)
  useTitle('Create a competition')

  useEffect(() => {
    try {
      sessionStorage.setItem(DRAFT_KEY, JSON.stringify(storable(draft)))
    } catch {
      // Private browsing or full storage: the form still works, it just is not kept.
    }
  }, [draft])

  const { config, scoring, advanced } = draft
  const set = (patch: Partial<Draft>) => setDraft((d) => ({ ...d, ...patch }))
  const setConfig = (patch: Partial<EventConfig>) => setDraft((d) => ({ ...d, config: { ...d.config, ...patch } }))
  const setScoring = (patch: Partial<ScoringRules>) => setDraft((d) => ({ ...d, scoring: { ...d.scoring, ...patch } }))
  const setStage = (i: number, patch: Partial<StageDraft>) => set({ stages: draft.stages.map((s, j) => (i === j ? { ...s, ...patch } : s)) })

  const teamNames = [...new Set(draft.teams.map((t) => t.trim()).filter(Boolean))]
  const setTeam = (i: number, name: string) => set({ teams: draft.teams.map((t, j) => (i === j ? name : t)) })
  const team = config.participation === 'team'
  // Quick play ignores anything configured in the advanced sections.
  const effective: Draft = advanced
    ? draft
    : { ...BLANK, config: { ...DEFAULT_CONFIG, name: config.name, participation: config.participation }, scoring: { ...DEFAULT_SCORING, incorrect: scoring.incorrect } }

  const named = () => {
    if (!config.name.trim()) {
      setNameError('Enter a name for the event, so players know they’re in the right room.')
      nameRef.current?.focus()
      return false
    }
    return true
  }

  const input = (): CreateEventInput => {
    const stageDrafts: StageDraft[] = [{ name: (advanced && draft.firstName) || (effective.stages.length ? 'Round 1' : 'Main round'), mode: effective.mode, questions: effective.questions, advance: advanced ? advance : 0 }, ...effective.stages]
    return {
      config: { ...effective.config, lateJoin: (isDemo || !team) && effective.config.lateJoin, name: config.name.trim(), capacity: Math.max(2, effective.config.capacity || DEFAULT_CONFIG.capacity) },
      stages: stageDrafts.map((s, i) => makeStage(`st${i + 1}`, s.name.trim() || `Stage ${i + 1}`, { ...s, questions: Math.max(1, s.questions || 10), scoring: s.scoring ?? effective.scoring })),
      teamNames: teamNames.length >= 2 ? teamNames : BLANK.teams,
      hostName: 'Host',
    }
  }

  /** A template never keeps the passcode. */
  const saveTemplate = async (id?: string) => {
    if (!named()) return
    setSending(true)
    const result = await request(id ? 'PUT' : 'POST', `/account/templates${id ? `/${id}` : ''}`, { name: config.name.trim(), config: { ...toSetup(input()), passcode: '' } })
    setSending(false)
    if (result.ok) toast({ tone: 'go', title: id ? 'Template updated' : 'Template saved', text: 'You’ll find it under Your events.' })
    else toast({ tone: 'stop', title: result.detail ?? describeRejection(result.code) })
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!named()) return
    setSending(true)
    setFailure(null)
    const result = await service.createEvent(input())
    setSending(false)
    if (!result.ok) return setFailure(result)
    forgetDraft()
    navigate(`/host/${result.code}`)
  }

  const summary: [string, string][] = [
    ['Players', team ? `${effective.advanced ? teamNames.length : 4} teams, up to ${effective.config.capacity} people` : `Individuals, up to ${effective.config.capacity}`],
    ['Mode', MODE_LABEL[effective.mode]],
    ['Points', `${signed(effective.scoring.correct)} correct, ${effective.scoring.incorrect ? `${signed(effective.scoring.incorrect)} wrong` : 'no penalty'}`],
    ['Timers', [effective.config.questionSeconds && `${effective.config.questionSeconds} s to buzz`, effective.config.answerSeconds && `${effective.config.answerSeconds} s to answer`].filter(Boolean).join(', ') || 'Off'],
    ['Entry', [effective.config.passcode ? 'Passcode' : 'Code only', effective.config.requireApproval && 'approval', effective.config.lateJoin ? 'late joining' : 'no late joining'].filter(Boolean).join(', ')],
    ['Stages', String(1 + effective.stages.length)],
  ]

  return (
    <Shell>
      <div className="create__head">
        <h1>Create a competition</h1>
        <Segmented
          label="Setup depth"
          value={advanced ? 'advanced' : 'quick'}
          onChange={(v) => set({ advanced: v === 'advanced' })}
          options={[
            { value: 'quick', label: 'Quick play' },
            { value: 'advanced', label: 'Advanced event' },
          ]}
        />
      </div>

      <form className="create" onSubmit={submit} noValidate>
        <div className="stack">
          {failure && (
            <Notice tone="stop" role="alert" title="The room wasn’t created">
              {describeRejection(failure.code, failure.detail)} What you typed is still here.
            </Notice>
          )}
          <Field label="Event name" error={nameError || undefined}>
            {(p) => (
              <input
                {...p}
                ref={nameRef}
                className="input"
                value={config.name}
                maxLength={60}
                placeholder="CS Department quiz"
                onChange={(e) => {
                  setNameError('')
                  setConfig({ name: e.target.value })
                }}
              />
            )}
          </Field>
          {(
            <div className="field">
              <span className="field__label">Who competes</span>
              <div>
                <Segmented
                  label="Who competes"
                  value={config.participation}
                  onChange={(participation) => setConfig({ participation })}
                  options={[
                    { value: 'individual', label: 'Individuals' },
                    { value: 'team', label: 'Teams' },
                  ]}
                />
              </div>
            </div>
          )}

          {!advanced && (
            <div className="field">
              <span className="field__label">Wrong answers</span>
              <div>
                <Segmented
                  label="Wrong answers"
                  value={scoring.incorrect ? 'lose' : 'none'}
                  onChange={(v) => setScoring({ incorrect: v === 'lose' ? -5 : 0 })}
                  options={[
                    { value: 'lose', label: 'Lose 5 points' },
                    { value: 'none', label: 'No penalty' },
                  ]}
                />
              </div>
              <span className="field__hint">A correct answer is worth 10. You can award any other number while playing.</span>
            </div>
          )}

          {advanced && (
            <div>
              <Group title="Competition" summary={`${MODE_LABEL[draft.mode]}, ${draft.questions} questions`}>
                <Field label="Buzzer mode" hint={{ classic: 'First accepted press answers. Everyone else is locked out.', ranked: 'Presses are queued in server order, so a miss passes to the next.', rebound: 'After a wrong answer you reopen to those who haven’t tried.' }[draft.mode]}>
                  {(p) => (
                    <select {...p} className="select" value={draft.mode} onChange={(e) => set({ mode: e.target.value as BuzzMode })}>
                      {Object.entries(MODE_LABEL).map(([value, label]) => (
                        <option key={value} value={value}>{label}</option>
                      ))}
                    </select>
                  )}
                </Field>
                <Field label="Planned questions">{(p) => <NumberInput {...p} value={draft.questions} min={1} max={100} onChange={(questions) => set({ questions })} />}</Field>
                <Field label="Participant capacity">{(p) => <NumberInput {...p} value={config.capacity} min={2} max={account?.maxCapacity ?? service.maxCapacity()} onChange={(capacity) => setConfig({ capacity })} />}</Field>
                {draft.mode === 'ranked' && (
                  <Field label="Capture window (seconds)" hint="How long after the first press others are still recorded.">
                    {(p) => <NumberInput {...p} value={config.captureWindowMs / 1000} min={0.1} max={isDemo ? 15 : 5} step={0.05} onChange={(n) => setConfig({ captureWindowMs: Math.round(n * 1000) })} />}
                  </Field>
                )}
              </Group>

              <Group title="Scoring and timers" summary={`${signed(scoring.correct)} / ${signed(scoring.incorrect)}`}>
                <Field label="Correct">{(p) => <NumberInput {...p} value={scoring.correct} min={0} onChange={(correct) => setScoring({ correct })} />}</Field>
                <Field label="Points lost for a wrong answer" hint="0 means no penalty.">
                  {(p) => <NumberInput {...p} value={-scoring.incorrect} min={0} onChange={(n) => setScoring({ incorrect: n ? -Math.abs(n) : 0 })} />}
                </Field>
                <Field label="Partial credit">{(p) => <NumberInput {...p} value={scoring.partial} min={0} onChange={(partial) => setScoring({ partial })} />}</Field>
                <Field label="Seconds to buzz" hint="0 turns the timer off.">{(p) => <NumberInput {...p} value={config.questionSeconds} min={0} max={600} onChange={(questionSeconds) => setConfig({ questionSeconds })} />}</Field>
                <Field label="Seconds to answer" hint="0 turns the timer off.">{(p) => <NumberInput {...p} value={config.answerSeconds} min={0} max={600} onChange={(answerSeconds) => setConfig({ answerSeconds })} />}</Field>
              </Group>

              {team && (
                <Group title="Teams" summary={`${teamNames.length} teams`}>
                  <fieldset className="create__teams">
                    <legend>Team names</legend>
                    <p className="small muted">At least two. Names are used exactly as typed.</p>
                    {draft.teams.map((name, i) => (
                      <div key={i} className="row">
                        <input className="input" aria-label={`Team ${i + 1} name`} value={name} maxLength={100} onChange={(e) => setTeam(i, e.target.value)} />
                        <Button size="sm" variant="quiet" aria-label={`Remove team ${i + 1}`} disabled={draft.teams.length <= 1}
                          onClick={() => set({ teams: draft.teams.filter((_, j) => j !== i) })}>Remove</Button>
                      </div>
                    ))}
                    {teamNames.length < 2 && <p className="small" role="alert">Add at least two team names, or the default four are used.</p>}
                    <Button size="sm" icon="plus" onClick={() => set({ teams: [...draft.teams, ''] })}>Add a team</Button>
                  </fieldset>
                  <Field label="Who may buzz">
                    {(p) => (
                      <select {...p} className="select" value={config.teamPolicy} onChange={(e) => setConfig({ teamPolicy: e.target.value as TeamPolicy })}>
                        <option value="any">Any team member</option>
                        <option value="captain">Only the captain</option>
                        <option value="selected">One member picked per round</option>
                      </select>
                    )}
                  </Field>
                  <Check label="Players choose their own team" hint="Otherwise you assign them in the waiting lobby." checked={config.selfSelectTeams} onChange={(selfSelectTeams) => setConfig({ selfSelectTeams })} />
                </Group>
              )}

              <Group title="Entry and privacy" summary={config.passcode ? 'Passcode set' : 'Open to anyone with the code'}>
                <Field label="Room passcode" hint="Optional. Leave blank for none.">{(p) => <input {...p} className="input" value={config.passcode} maxLength={24} autoComplete="off" onChange={(e) => setConfig({ passcode: e.target.value })} />}</Field>
                <Check label="Approve each person before they join" checked={config.requireApproval} onChange={(requireApproval) => setConfig({ requireApproval })} />
                {(isDemo || !team) && <Check label="Allow joining after the start" checked={config.lateJoin} onChange={(lateJoin) => setConfig({ lateJoin })} />}
              </Group>

              <Group title="Scoreboard and audience" summary={config.spectators ? 'Spectators allowed' : 'No spectators'}>
                <Field label="Players see scores">
                  {(p) => (
                    <select {...p} className="select" value={config.leaderboard} onChange={(e) => setConfig({ leaderboard: e.target.value as LeaderboardVisibility })}>
                      <option value="live">Live</option>
                      <option value="between-rounds">Between questions only</option>
                      <option value="hidden">Not until the end</option>
                    </select>
                  )}
                </Field>
                <Check label="Allow a read-only spectator view" checked={config.spectators} onChange={(spectators) => setConfig({ spectators })} />
              </Group>

              <Group title="More stages" summary={draft.stages.length ? `${draft.stages.length} after the first` : 'Single stage'}>
                {draft.stages.length > 0 && <Field label="Suggested qualifiers from the first stage" hint="0 suggests everyone. Confirm the final list during the event.">
                  {(p) => <NumberInput {...p} value={advance} min={0} max={500} onChange={setAdvance} />}
                </Field>}
                {draft.stages.map((s, i) => (
                  <fieldset key={i} className="create__stage">
                    <legend>Stage {i + 2}</legend>
                    <input className="input input--sm" aria-label="Stage name" value={s.name} onChange={(e) => setStage(i, { name: e.target.value })} />
                    <select className="select select--sm" aria-label="Stage mode" value={s.mode} onChange={(e) => setStage(i, { mode: e.target.value as BuzzMode })}>
                      {Object.entries(MODE_LABEL).map(([value, label]) => (
                        <option key={value} value={value}>{label}</option>
                      ))}
                    </select>
                    <Button size="sm" variant="quiet" onClick={() => set({ stages: draft.stages.filter((_, j) => j !== i) })}>Remove</Button>
                  </fieldset>
                ))}
                <div>
                  <Button size="sm" icon="plus" onClick={() => set({ stages: [...draft.stages, { name: ['Semi-final', 'Final', 'Tiebreaker'][draft.stages.length] ?? `Stage ${draft.stages.length + 2}`, mode: 'classic', questions: 10, advance: 0 }] })}>
                    Add stage
                  </Button>
                </div>
              </Group>
              {isDemo && <p className="small muted create__note">Co-hosts and moderators are invited from the host screen once the room exists.</p>}
            </div>
          )}
        </div>

        <aside className="create__summary" aria-label="Event summary">
          <h2>{config.name.trim() || 'Untitled event'}</h2>
          <dl>
            {summary.map(([term, value]) => (
              <div key={term}>
                <dt>{term}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
          <Button type="submit" variant="go" size="lg" block disabled={sending}>
            {sending ? 'Creating…' : 'Create and open lobby'}
          </Button>
          {account?.me ? (
            <>
              <div className="row row--wrap">
                {template && <Button size="sm" disabled={sending} onClick={() => void saveTemplate(template.id)}>Update template</Button>}
                <Button size="sm" disabled={sending} onClick={() => void saveTemplate()}>Save as {template ? 'new ' : ''}template</Button>
              </div>
              <p className="small muted">Saved to your account, so you can open it from any device.</p>
            </>
          ) : account && !account.guestRooms ? (
            <p className="small"><Link to="/account" state={{ from: '/create' }}>Sign in</Link> first: creating events without an account is off here.</p>
          ) : (
            <p className="small muted">No account needed. You’ll get a recovery key for this room.</p>
          )}
        </aside>
      </form>
    </Shell>
  )
}
