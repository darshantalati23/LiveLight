/** Messages as the server defines them. See docs/ws-protocol.md and server live/Views.java. */
import { DEFAULT_CONFIG, makeStage } from '../../domain/engine'
import type { Buzz, Command, DisplayState, LeaderboardVisibility, LogEntry, LogKind, Participant, ParticipantStatus, Phase, RejectionCode, Room, Round, ScoreEntry, ScoringRules, Stage, Team, Timer } from '../../domain/types'
import type { Cohost } from './api'

type WireStanding = { participantId: string; name: string; score: number; rank: number; tied: boolean }
type WireBuzz = { id: string; participantId: string; name: string; contestantId: string; contestantName: string; position: number; offsetMs: number; state: Buzz['state']; points: number | null }
type WireStage = Omit<Stage, 'status' | 'scoring' | 'advance' | 'eligible' | 'captureWindowMs'> & {
  status: Uppercase<Stage['status']>; pointsCorrect: number; pointsIncorrect: number; pointsPartial: number; captureMs: number; qualifyCount: number
}

interface WireGame {
  code: string
  name: string
  status: 'open' | 'finished' | 'suspended'
  phase: Phase
  paused: boolean
  locked: boolean
  hostAway: boolean
  leaderboard: LeaderboardVisibility
  stageName: string
  questions: number
  participation?: Room['config']['participation']
  stageId?: string
  mode?: Stage['mode']
  stageStatus?: Stage['status']
  round: {
    id: string | null
    question: number
    attempt: number
    practice: boolean
    outcome: Round['outcome']
    openedAt: number | null
    excluded: string[]
    buzz: WireBuzz | null
  }
  timer: { kind: Timer['kind']; totalMs: number; remainingMs: number; endsAt: number | null } | null
  display: DisplayState
  /** Null while scores are hidden from this role. */
  standings: WireStanding[] | null
  stageStandings?: WireStanding[] | null
  createdAt: number
  startedAt: number | null
  finishedAt: number | null
}

interface WirePerson {
  id: string
  name: string
  connected: boolean
  /** The rest is only sent to the host. */
  status?: ParticipantStatus
  ready?: boolean
  joinedAt?: number
  teamId?: string | null
}

/** The host, player and public views share `game`; the other parts depend on the role. */
export interface WireView {
  game: WireGame
  me?: { id: string; name: string; status: ParticipantStatus; ready: boolean; teamId?: string | null; teamName?: string | null; buzzBlocked?: string | null; queuePosition?: number | null; selfSelectTeams?: boolean }
  buzzes?: number
  people?: WirePerson[]
  settings?: {
    capacity: number
    lateJoin: boolean
    requireApproval: boolean
    hasPasscode: boolean
    spectators: boolean
    questionSeconds: number
    answerSeconds: number
    scoring: ScoringRules
  }
  scores?: WireScore[]
  log?: { seq: number; at: number; kind: LogKind; data: { text: string; by: string; question: number; attempt: number; phase: Phase; practice: boolean; participantId: string | null; result: LogEntry['result'] | null; stageId?: string } }[]
  teams?: (Pick<Team, 'id' | 'name'> & Partial<Team>)[]
  stages?: WireStage[]
  stageBoards?: Record<string, WireStanding[]>
  queue?: WireBuzz[]
  previous?: Room['previousAttempts']
  eligibleCount?: number
  selfSelectTeams?: boolean
  you?: Room['you'] | null
  cohosts?: Cohost[]
  owned?: boolean
  scoreCount?: number
  undoable?: WireScore | null
  outcomes?: Record<string, 'answered' | 'missed'>
  judgedQuestions?: number
}

export type WireScore = Omit<ScoreEntry, 'by' | 'contestantId' | 'stageId'> & { by?: string; contestantId?: string; stageId?: string }

export type ServerMessage =
  | { kind: 'ack'; commandId: string; status: 'accepted' | 'rejected'; code: RejectionCode | null; detail: string | null; roomVersion: number; serverTime: number }
  | { kind: 'event'; type: 'room.snapshot'; version: number; serverTime: number; payload: WireView; degraded?: boolean }
  | { kind: 'heartbeat'; serverTime: number }
  | { kind: 'error'; code: string; detail: string }

/** Shown to the host once, after creating a room or replacing the key. Memory only. */
export interface Secrets {
  passcode?: string
  recoveryKey?: string
}

const STAGE = 'main'

/** @param clockOffset server time minus this device's time, so countdowns agree on every screen */
/** One ledger entry as the desk and the score-history pages send it. */
export function toScore(s: WireScore, stageId: string): ScoreEntry {
  return { ...s, contestantId: s.contestantId ?? s.participantId ?? '', stageId: s.stageId ?? stageId, by: s.by ?? 'Host' }
}

export function toRoom(view: WireView, secrets: Secrets, clockOffset: number): Room {
  const { game, me, settings } = view
  const person = (p: WirePerson): Participant => ({
    id: p.id,
    name: p.name,
    teamId: p.teamId ?? null,
    status: p.status ?? 'active',
    connection: p.connected ? 'connected' : 'disconnected',
    ready: p.ready ?? false,
    demo: false,
    joinedAt: p.joinedAt ?? 0,
  })
  const participants = (view.people ?? []).map(person)
  if (me) participants.push(person({ ...me, connected: true }))
  const buzz = game.round.buzz
  // A player is sent nobody else, except whoever is answering.
  if (buzz && !participants.some((p) => p.id === buzz.participantId))
    participants.push(person({ id: buzz.participantId, name: buzz.name, teamId: game.participation === 'team' ? buzz.contestantId : null, connected: true }))
  const stageId = game.stageId ?? STAGE
  const mapRows = (rows: WireStanding[]) => rows.map(({ participantId, ...row }) => ({ ...row, contestantId: participantId, members: 1 }))
  const teams = (view.teams ?? []).map((t) => ({ ...t, captainId: t.captainId ?? null, selectedId: t.selectedId ?? null }))
  if (me?.teamId && me.teamName && !teams.some((t) => t.id === me.teamId))
    teams.push({ id: me.teamId, name: me.teamName, captainId: null, selectedId: null })
  const stages = view.stages?.map((s) => makeStage(s.id, s.name, {
    mode: s.mode, questions: s.questions, status: s.status.toLowerCase() as Stage['status'], advance: s.qualifyCount,
    captureWindowMs: s.captureMs, teamPolicy: s.teamPolicy,
    scoring: { correct: s.pointsCorrect, incorrect: s.pointsIncorrect, partial: s.pointsPartial },
  })) ?? [makeStage(stageId, game.stageName, { questions: game.questions, mode: game.mode ?? 'classic', status: game.stageStatus ?? 'active', ...(settings && { scoring: settings.scoring }) })]
  const currentStage = stages.find((s) => s.id === stageId)
  const queue = view.queue?.length ? view.queue : buzz ? [buzz] : []

  return {
    code: game.code,
    config: {
      ...DEFAULT_CONFIG,
      ...settings,
      name: game.name,
      participation: game.participation ?? 'individual',
      teamPolicy: currentStage?.teamPolicy ?? 'any',
      selfSelectTeams: view.selfSelectTeams ?? me?.selfSelectTeams ?? false,
      leaderboard: game.leaderboard,
      // Only its hash is kept, so after a reload nobody can be shown the passcode.
      passcode: settings?.hasPasscode ? (secrets.passcode ?? '(set when you created the room)') : '',
    },
    status: game.status,
    phase: game.phase,
    paused: game.paused,
    hostAway: game.hostAway,
    locked: game.locked,
    stages,
    activeStageId: stageId,
    participants,
    teams,
    round: {
      id: game.round.id ?? undefined,
      question: game.round.question,
      attempt: game.round.attempt,
      practice: game.round.practice,
      outcome: game.round.outcome,
      openedAt: game.round.openedAt,
      captureEndsAt: game.timer?.kind === 'capture' && game.timer.endsAt ? game.timer.endsAt - clockOffset : null,
      excluded: game.round.excluded,
      buzzes: queue.map((b) => ({ ...b, contestantId: b.contestantId ?? b.participantId, points: b.points ?? undefined })),
    },
    timer: game.timer && { ...game.timer, endsAt: game.timer.endsAt && game.timer.endsAt - clockOffset },
    scores: (view.scores ?? []).map((s) => toScore(s, stageId)),
    scoreCount: view.scoreCount,
    undoable: view.undoable === undefined ? undefined : view.undoable && toScore(view.undoable, stageId),
    questionOutcomes: view.outcomes && Object.fromEntries(Object.entries(view.outcomes).map(([q, o]) => [Number(q), o])),
    judgedQuestions: view.judgedQuestions,
    standings: mapRows(game.standings ?? []),
    stageBoards: Object.fromEntries(Object.entries(view.stageBoards ?? { [stageId]: game.stageStandings ?? [] }).map(([id, rows]) => [id, mapRows(rows)])),
    myEligibility: me?.buzzBlocked === undefined ? undefined : { blocked: me.buzzBlocked, position: me.queuePosition ?? null, selfSelectTeams: !!me.selfSelectTeams },
    eligibleCount: view.eligibleCount,
    previousAttempts: view.previous,
    log: (view.log ?? []).map(({ seq, at, kind, data }) => ({
      ...data,
      seq,
      at,
      kind,
      stageId: data.stageId ?? stageId,
      participantId: data.participantId ?? undefined,
      contestantId: data.participantId ?? undefined,
      result: data.result ?? undefined,
    })),
    myBuzzes: view.buzzes,
    display: game.display,
    organizers: (view.cohosts ?? []).map((c) => ({ ...c, token: '' })),
    you: view.you ?? undefined,
    owned: view.owned,
    hostName: 'Host',
    recoveryKey: secrets.recoveryKey ?? '',
    createdAt: game.createdAt,
    startedAt: game.startedAt,
    finishedAt: game.finishedAt,
    seq: 0,
    sample: false,
  }
}

export interface WireCommand {
  type: string
  attemptId?: string
  payload: object
}

/** Null for a command only the demonstration has. */
export function toWire(c: Command): WireCommand | null {
  switch (c.type) {
    case 'buzz':
    case 'round.close':
    case 'round.reopen':
    case 'round.next':
      return { type: c.type, attemptId: c.roundId, payload: {} }
    case 'judge':
      return { type: c.type, attemptId: c.roundId, payload: { result: c.result, points: c.points, buzzId: c.buzzId } }
    case 'ready':
      return { type: c.type, payload: { ready: c.ready } }
    case 'event.start':
    case 'event.finish':
      return { type: c.type, payload: {} }
    case 'event.pause':
      return { type: c.type, payload: { paused: c.paused } }
    case 'round.arm':
      return { type: c.type, payload: { practice: !!c.practice, stageId: c.stageId } }
    case 'score.adjust':
      return { type: c.type, payload: { contestantId: c.contestantId, stageId: c.stageId, delta: c.delta, action: c.action, note: c.note } }
    case 'team.create':
    case 'team.rename':
      return { type: 'team.save', payload: { name: c.name, teamId: c.type === 'team.rename' ? c.id : undefined } }
    case 'team.remove':
      return { type: c.type, payload: { teamId: c.id } }
    case 'team.role':
      return { type: c.role === 'captain' ? 'team.captain' : 'team.player', payload: { teamId: c.id, participantId: c.participantId } }
    case 'team.select':
      return { type: c.type, payload: { teamId: c.teamId } }
    case 'participant.team':
      return { type: 'team.assign', payload: { participantIds: c.ids, teamId: c.teamId } }
    case 'stage.save': {
      const s = c.stage
      return { type: c.type, payload: { stageId: s.id || undefined, name: s.name, mode: s.mode, teamPolicy: s.teamPolicy ?? 'any', questions: s.questions, ...s.scoring, captureMs: s.captureWindowMs ?? 750, qualifyCount: s.advance } }
    }
    case 'stage.close':
      return { type: 'stage.complete', payload: { stageId: c.stageId } }
    case 'stage.advance':
      return { type: c.type, payload: { stageId: c.stageId, nextStageId: c.nextStageId, contestantIds: c.contestantIds } }
    case 'score.undo':
      return { type: c.type, payload: { entryId: c.entryId } }
    case 'timer.start':
    case 'timer.add':
      return { type: c.type, attemptId: c.roundId, payload: { seconds: c.seconds, stageId: c.stageId, buzzId: c.buzzId } }
    case 'timer.toggle':
      return { type: 'timer.hold', attemptId: c.roundId, payload: { held: c.held, stageId: c.stageId, buzzId: c.buzzId } }
    case 'entries.lock':
      return { type: c.type, payload: { locked: c.locked } }
    case 'participant.status':
      return { type: c.type, payload: { ids: c.ids, status: c.status } }
    case 'participant.rename':
      return { type: c.type, payload: { participantId: c.id, name: c.name } }
    case 'display.set':
      return { type: c.type, payload: c.patch }
    default:
      return null
  }
}
