/**
 * Shared contract between the UI and whatever owns competition state.
 * In the prototype that owner is the local mock (src/services/mock); in
 * production it is the Spring Boot service. UI code imports only from here
 * and from services/competitionService.
 */

export type Participation = 'individual' | 'team'
export type BuzzMode = 'classic' | 'ranked' | 'rebound'
export type TeamPolicy = 'any' | 'captain' | 'selected'
export type LeaderboardVisibility = 'live' | 'between-rounds' | 'hidden'

export interface ScoringRules {
  correct: number
  /** Zero or negative. */
  incorrect: number
  partial: number
}

export interface EventConfig {
  name: string
  participation: Participation
  capacity: number
  lateJoin: boolean
  requireApproval: boolean
  /** Empty string means no passcode. */
  passcode: string
  teamPolicy: TeamPolicy
  selfSelectTeams: boolean
  leaderboard: LeaderboardVisibility
  spectators: boolean
  /** 0 disables the timer. */
  questionSeconds: number
  answerSeconds: number
  captureWindowMs: number
}

export type StageStatus = 'upcoming' | 'active' | 'completed'

export interface Stage {
  id: string
  name: string
  mode: BuzzMode
  questions: number
  scoring: ScoringRules
  status: StageStatus
  /** How many contestants go through from this stage; 0 = no cut. */
  advance: number
  /** Contestant ids allowed to play this stage; null = everyone. */
  eligible: string[] | null
}

export type ParticipantStatus = 'pending' | 'active' | 'suspended' | 'removed'
export type Connection = 'connected' | 'reconnecting' | 'disconnected'

export interface Participant {
  id: string
  name: string
  teamId: string | null
  status: ParticipantStatus
  connection: Connection
  ready: boolean
  /** Simulated player added by the prototype. */
  demo: boolean
  joinedAt: number
}

export interface Team {
  id: string
  name: string
  captainId: string | null
  /** The member nominated to buzz when the policy is "selected". */
  selectedId: string | null
}

export type BuzzState = 'queued' | 'answering' | 'correct' | 'incorrect' | 'partial' | 'void' | 'skipped'

export interface Buzz {
  participantId: string
  contestantId: string
  /** Milliseconds after the buzzer opened, as observed by the server. */
  offsetMs: number
  state: BuzzState
  judgedBy?: string
  points?: number
}

export type Phase = 'lobby' | 'ready' | 'armed' | 'answering' | 'resolved' | 'finished'
export type Outcome = 'correct' | 'incorrect' | 'partial' | 'void' | 'unanswered'

export interface Round {
  question: number
  attempt: number
  openedAt: number | null
  captureEndsAt: number | null
  buzzes: Buzz[]
  /** Contestants who already used their attempt on this question. */
  excluded: string[]
  outcome: Outcome | null
  practice: boolean
}

export interface Timer {
  kind: 'question' | 'answer'
  totalMs: number
  /** Set while running; null while held or expired. */
  endsAt: number | null
  remainingMs: number
  heldByPause?: boolean
}

export type ScoreAction = 'correct' | 'incorrect' | 'partial' | 'bonus' | 'penalty' | 'correction' | 'undo'

export interface ScoreEntry {
  id: string
  seq: number
  contestantId: string
  stageId: string
  question: number
  delta: number
  action: ScoreAction
  note: string
  by: string
  at: number
  /** Id of the entry this one reverses. History is appended, never deleted. */
  reverses: string | null
}

export type LogKind = 'event' | 'round' | 'buzz' | 'judge' | 'score' | 'people' | 'connection'

export interface LogEntry {
  seq: number
  at: number
  kind: LogKind
  text: string
  by: string
  stageId: string
  question: number
  attempt: number
  phase: Phase
  /** Structured fields so reports never parse `text`. */
  participantId?: string
  contestantId?: string
  result?: JudgeResult
  /** Place in the buzz order, from 1. */
  position?: number
  /** Practice activity is kept in history but never counted. */
  practice?: boolean
}

export type SceneId =
  | 'auto'
  | 'welcome'
  | 'join'
  | 'lobby'
  | 'stage'
  | 'leaderboard'
  | 'intermission'
  | 'hidden'
  | 'podium'
  | 'completed'

export interface DisplayState {
  scene: SceneId
  announcement: string
  hideScores: boolean
}

export type Permission =
  | 'rounds'
  | 'adjudicate'
  | 'award'
  | 'correct'
  | 'participants'
  | 'teams'
  | 'display'
  | 'history'
  | 'settings'

export type OrganizerRole = 'quizmaster' | 'scorekeeper' | 'assistant' | 'custom'

export interface Organizer {
  id: string
  name: string
  role: OrganizerRole
  permissions: Permission[]
  token: string
  accepted: boolean
}

export type RoomStatus = 'open' | 'finished' | 'suspended' | 'expired'

export interface Room {
  code: string
  config: EventConfig
  status: RoomStatus
  phase: Phase
  paused: boolean
  /** Set by the server while the host's connection is down. */
  hostAway?: boolean
  /** True while new entries are refused. */
  locked: boolean
  stages: Stage[]
  activeStageId: string
  participants: Participant[]
  teams: Team[]
  round: Round
  timer: Timer | null
  scores: ScoreEntry[]
  log: LogEntry[]
  display: DisplayState
  organizers: Organizer[]
  hostName: string
  /** Lets a guest host reclaim the room. Never sent to other roles in production. */
  recoveryKey: string
  createdAt: number
  startedAt: number | null
  finishedAt: number | null
  seq: number
  /** Data generated for the prototype rather than a real event. */
  sample: boolean
}

export type Actor =
  | { kind: 'host'; id: string; name: string }
  | { kind: 'moderator'; id: string; name: string }
  | { kind: 'participant'; id: string; name: string }
  | { kind: 'admin'; id: string; name: string }
  | { kind: 'system'; id: string; name: string }

export type JudgeResult = 'correct' | 'incorrect' | 'partial' | 'void'

export type Command =
  | { type: 'join'; participantId: string; name: string; passcode?: string; teamId?: string | null; demo?: boolean }
  | { type: 'presence'; participantId: string; connection: Connection }
  | { type: 'host.presence'; away: boolean }
  | { type: 'ready'; participantId: string; ready: boolean }
  | { type: 'participant.status'; ids: string[]; status: ParticipantStatus }
  | { type: 'participant.rename'; id: string; name: string }
  | { type: 'participant.team'; ids: string[]; teamId: string | null }
  | { type: 'team.create'; name: string }
  | { type: 'team.rename'; id: string; name: string }
  | { type: 'team.remove'; id: string }
  | { type: 'team.role'; id: string; role: 'captain' | 'selected'; participantId: string | null }
  | { type: 'entries.lock'; locked: boolean }
  | { type: 'event.start' }
  | { type: 'event.finish' }
  | { type: 'event.pause'; paused: boolean }
  | { type: 'round.arm'; practice?: boolean }
  | { type: 'round.close' }
  | { type: 'round.reopen' }
  | { type: 'round.next' }
  | { type: 'buzz'; participantId: string; question: number; attempt: number }
  | { type: 'judge'; result: JudgeResult; participantId: string; question: number; attempt: number; points?: number }
  | { type: 'score.adjust'; contestantId: string; delta: number; action: 'bonus' | 'penalty' | 'correction'; note: string }
  | { type: 'score.undo' }
  | { type: 'timer.start'; seconds: number; kind: Timer['kind'] }
  | { type: 'timer.toggle' }
  | { type: 'timer.add'; seconds: number }
  | { type: 'timer.expire'; endsAt: number }
  | { type: 'stage.add'; name: string; mode: BuzzMode }
  | { type: 'stage.update'; id: string; patch: Partial<Pick<Stage, 'name' | 'mode' | 'questions' | 'scoring' | 'advance'>> }
  | { type: 'stage.remove'; id: string }
  | { type: 'stage.complete'; qualifiers: string[] | null }
  | { type: 'display.set'; patch: Partial<DisplayState> }
  | { type: 'config.update'; patch: Partial<EventConfig> }
  | { type: 'organizer.invite'; organizer: Omit<Organizer, 'accepted'> }
  | { type: 'organizer.accept'; token: string }
  | { type: 'organizer.revoke'; id: string }
  | { type: 'room.suspend'; suspended: boolean }

export type RejectionCode =
  | 'NOT_FOUND'
  | 'EXPIRED'
  | 'SUSPENDED'
  | 'FINISHED'
  | 'BAD_PASSCODE'
  | 'ROOM_FULL'
  | 'REGISTRATION_CLOSED'
  | 'NAME_TAKEN'
  | 'NAME_INVALID'
  | 'REMOVED'
  | 'NOT_ELIGIBLE'
  | 'STALE_ROUND'
  | 'BUZZER_CLOSED'
  | 'BEATEN'
  | 'PAUSED'
  | 'ALREADY_DONE'
  | 'NO_ELIGIBLE'
  | 'UNAUTHORIZED'
  | 'NOT_ALLOWED_NOW'
  | 'OFFLINE'
  | 'SERVICE_UNAVAILABLE'
  | 'MAINTENANCE'

export type CommandResult =
  | { ok: true; room: Room }
  | { ok: false; code: RejectionCode; detail?: string }

export interface PlatformConfig {
  maintenance: boolean
  maxCapacity: number
  retentionDays: number
  features: { spectators: boolean }
}
