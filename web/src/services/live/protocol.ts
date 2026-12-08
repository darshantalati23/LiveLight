/** Messages as the server defines them. See docs/ws-protocol.md and server live/Views.java. */
import { DEFAULT_CONFIG, makeStage } from '../../domain/engine'
import type { Command, DisplayState, LeaderboardVisibility, LogEntry, LogKind, Participant, ParticipantStatus, Phase, RejectionCode, Room, Round, ScoreAction, ScoringRules, Timer } from '../../domain/types'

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
  round: {
    id: string | null
    question: number
    attempt: number
    practice: boolean
    outcome: Round['outcome']
    openedAt: number | null
    excluded: string[]
    buzz: { participantId: string; name: string; offsetMs: number; state: 'answering' | 'correct' | 'incorrect' | 'partial' | 'void'; points: number | null } | null
  }
  timer: { kind: Timer['kind']; totalMs: number; remainingMs: number; endsAt: number | null } | null
  display: DisplayState
  /** Null while scores are hidden from this role. */
  standings: { participantId: string; name: string; score: number; rank: number; tied: boolean }[] | null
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
}

/** The host, player and public views share `game`; the other parts depend on the role. */
export interface WireView {
  game: WireGame
  me?: { id: string; name: string; status: ParticipantStatus; ready: boolean }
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
  scores?: { id: string; seq: number; participantId: string; question: number; delta: number; action: ScoreAction; note: string; at: number; reverses: string | null }[]
  log?: { seq: number; at: number; kind: LogKind; data: { text: string; by: string; question: number; attempt: number; phase: Phase; practice: boolean; participantId: string | null; result: LogEntry['result'] | null } }[]
}

export type ServerMessage =
  | { kind: 'ack'; commandId: string; status: 'accepted' | 'rejected'; code: RejectionCode | null; detail: string | null; roomVersion: number; serverTime: number }
  | { kind: 'event'; type: 'room.snapshot'; version: number; serverTime: number; payload: WireView }
  | { kind: 'heartbeat'; serverTime: number }
  | { kind: 'error'; code: string; detail: string }

/** Shown to the host once, after creating a room or replacing the key. Memory only. */
export interface Secrets {
  passcode?: string
  recoveryKey?: string
}

const STAGE = 'main'

/** @param clockOffset server time minus this device's time, so countdowns agree on every screen */
export function toRoom(view: WireView, secrets: Secrets, clockOffset: number): Room {
  const { game, me, settings } = view
  const person = (p: WirePerson): Participant => ({
    id: p.id,
    name: p.name,
    teamId: null,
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
    participants.push(person({ id: buzz.participantId, name: buzz.name, connected: true }))

  return {
    code: game.code,
    config: {
      ...DEFAULT_CONFIG,
      ...settings,
      name: game.name,
      leaderboard: game.leaderboard,
      // Only its hash is kept, so after a reload nobody can be shown the passcode.
      passcode: settings?.hasPasscode ? (secrets.passcode ?? '(set when you created the room)') : '',
    },
    status: game.status,
    phase: game.phase,
    paused: game.paused,
    hostAway: game.hostAway,
    locked: game.locked,
    stages: [makeStage(STAGE, game.stageName, { questions: game.questions, status: 'active', ...(settings && { scoring: settings.scoring }) })],
    activeStageId: STAGE,
    participants,
    teams: [],
    round: {
      id: game.round.id ?? undefined,
      question: game.round.question,
      attempt: game.round.attempt,
      practice: game.round.practice,
      outcome: game.round.outcome,
      openedAt: game.round.openedAt,
      captureEndsAt: null,
      excluded: game.round.excluded,
      buzzes: buzz ? [{ participantId: buzz.participantId, contestantId: buzz.participantId, offsetMs: buzz.offsetMs, state: buzz.state, points: buzz.points ?? undefined }] : [],
    },
    timer: game.timer && { ...game.timer, endsAt: game.timer.endsAt && game.timer.endsAt - clockOffset },
    scores: (view.scores ?? []).map(({ participantId, ...s }) => ({ ...s, contestantId: participantId, stageId: STAGE, by: 'Host' })),
    standings: (game.standings ?? []).map(({ participantId, ...s }) => ({ ...s, contestantId: participantId, members: 1 })),
    log: (view.log ?? []).map(({ seq, at, kind, data }) => ({
      ...data,
      seq,
      at,
      kind,
      stageId: STAGE,
      participantId: data.participantId ?? undefined,
      contestantId: data.participantId ?? undefined,
      result: data.result ?? undefined,
    })),
    myBuzzes: view.buzzes,
    display: game.display,
    organizers: [],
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
      return { type: c.type, attemptId: c.roundId, payload: { result: c.result, points: c.points } }
    case 'ready':
      return { type: c.type, payload: { ready: c.ready } }
    case 'event.start':
    case 'event.finish':
      return { type: c.type, payload: {} }
    case 'event.pause':
      return { type: c.type, payload: { paused: c.paused } }
    case 'round.arm':
      return { type: c.type, payload: { practice: !!c.practice } }
    case 'score.adjust':
      return { type: c.type, payload: { participantId: c.contestantId, delta: c.delta, action: c.action, note: c.note } }
    case 'score.undo':
      return { type: c.type, payload: { entryId: c.entryId } }
    case 'timer.start':
    case 'timer.add':
      return { type: c.type, payload: { seconds: c.seconds } }
    case 'timer.toggle':
      return { type: 'timer.hold', payload: { held: c.held } }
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
