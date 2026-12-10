/**
 * Shared contract between the UI and whatever owns competition state.
 * That owner is the Spring Boot server (src/services/live) or, in the
 * demonstration, a simulation in this browser (src/services/mock).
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
  teamPolicy?: TeamPolicy
  captureWindowMs?: number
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

export type BuzzState = 'queued' | 'answering' | 'correct' | 'incorrect' | 'partial' | 'void' | 'skipped' | 'pass'

export interface Buzz {
  id?: string
  position?: number
  contestantName?: string
  participantId: string
  contestantId: string
  /** Milliseconds after the buzzer opened, as observed by the server. */
  offsetMs: number
  state: BuzzState
  judgedBy?: string
  points?: number
}

export type Phase = 'lobby' | 'ready' | 'armed' | 'capturing' | 'answering' | 'resolved' | 'finished'
export type Outcome = 'correct' | 'incorrect' | 'partial' | 'void' | 'unanswered' | 'pass' | 'exhausted'

export interface Round {
  /** The server's id for this opening of the buzzer. Sent back with every press. */
  id?: string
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
  kind: 'question' | 'answer' | 'capture'
  totalMs: number
  /** Set while running; null while held or expired. */
  endsAt: number | null
  remainingMs: number
  heldByPause?: boolean
}

export type ScoreAction = 'correct' | 'incorrect' | 'partial' | 'bonus' | 'penalty' | 'correction' | 'undo'

export interface ScoreEntry {
  participantId?: string | null
  recordedBy?: string | null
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
  /** Set by the server: a later undo took this entry back. The desk only holds recent entries, so the undo may not be in `scores`. */
  reversed?: boolean
}

export interface Standing {
  contestantId: string
  name: string
  score: number
  /** Shared ranks: 1, 2, 2, 4. */
  rank: number
  tied: boolean
  members: number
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
  /** When an unused invitation stops working. */
  inviteExpiresAt?: number | null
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
  /** Ranked by the server, which does not send other roles the score history. */
  standings?: Standing[]
  stageBoards?: Record<string, Standing[]>
  myEligibility?: { blocked: string | null; position: number | null; selfSelectTeams: boolean }
  eligibleCount?: number
  previousAttempts?: { number: number; outcome: string; contestantId: string | null; participantId: string | null }[]
  /** How often this player has buzzed, when the log is not sent. */
  myBuzzes?: number
  /** Live desks hold only the newest history; the server says how much there is and sums up the rest. */
  log: LogEntry[]
  /** Score entries in all, when `scores` holds only the newest. */
  scoreCount?: number
  /** What "Undo last" takes back, however old. Null when nothing can be undone. */
  undoable?: ScoreEntry | null
  /** How each question of the active stage ended, by question number. */
  questionOutcomes?: Record<number, 'answered' | 'missed'>
  /** Questions with a judged answer, over the whole event. */
  judgedQuestions?: number
  display: DisplayState
  organizers: Organizer[]
  /** Set when this desk belongs to a co-host. */
  you?: Pick<Organizer, 'id' | 'name' | 'role' | 'permissions'>
  /** Saved to an organiser's account. */
  owned?: boolean
  hostName: string
  /** Lets a guest host reclaim the room. The real server shows it once, so it is usually empty. */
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

export type JudgeResult = 'correct' | 'incorrect' | 'partial' | 'void' | 'pass'

export type Command =
  | { type: 'join'; participantId: string; name: string; passcode?: string; teamId?: string | null; demo?: boolean }
  | { type: 'presence'; participantId: string; connection: Connection }
  | { type: 'host.presence'; away: boolean }
  | { type: 'ready'; participantId: string; ready: boolean }
  | { type: 'participant.status'; ids: string[]; status: ParticipantStatus }
  | { type: 'participant.rename'; id: string; name: string }
  | { type: 'participant.team'; ids: string[]; teamId: string | null }
  | { type: 'team.select'; teamId: string }
  | { type: 'team.create'; name: string }
  | { type: 'team.rename'; id: string; name: string }
  | { type: 'team.remove'; id: string }
  | { type: 'team.role'; id: string; role: 'captain' | 'selected'; participantId: string | null }
  | { type: 'entries.lock'; locked: boolean }
  | { type: 'event.start' }
  | { type: 'event.finish' }
  | { type: 'event.pause'; paused: boolean }
  | { type: 'round.arm'; practice?: boolean; stageId?: string }
  | { type: 'round.close'; roundId?: string }
  | { type: 'round.reopen'; roundId?: string }
  | { type: 'round.next'; roundId?: string }
  | { type: 'buzz'; roundId?: string; participantId: string; question: number; attempt: number }
  | { type: 'judge'; roundId?: string; buzzId?: string; result: JudgeResult; participantId: string; question: number; attempt: number; points?: number }
  | { type: 'score.adjust'; contestantId: string; delta: number; action: 'bonus' | 'penalty' | 'correction'; note: string; stageId?: string }
  | { type: 'score.undo'; entryId?: string }
  | { type: 'timer.start'; seconds: number; kind: Timer['kind']; stageId?: string; roundId?: string; buzzId?: string }
  | { type: 'timer.toggle'; held?: boolean; stageId?: string; roundId?: string; buzzId?: string }
  | { type: 'timer.add'; seconds: number; stageId?: string; roundId?: string; buzzId?: string }
  | { type: 'timer.expire'; endsAt: number }
  | { type: 'stage.add'; name: string; mode: BuzzMode }
  | { type: 'stage.update'; id: string; patch: Partial<Pick<Stage, 'name' | 'mode' | 'questions' | 'scoring' | 'advance'>> }
  | { type: 'stage.remove'; id: string }
  | { type: 'stage.complete'; qualifiers: string[] | null }
  | { type: 'stage.save'; stage: Stage }
  | { type: 'stage.advance'; stageId: string; nextStageId: string; contestantIds: string[] }
  | { type: 'stage.close'; stageId: string }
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
  | 'INVALID'
  | 'BAD_RECOVERY_KEY'
  | 'SPECTATORS_OFF'
  | 'RATE_LIMITED'
  | 'COMMAND_ID_CONFLICT'
  | 'BAD_ORIGIN'
  | 'SIGNED_OUT'
  | 'BAD_LOGIN'
  | 'FORBIDDEN'
  | 'CONFIRM_PASSWORD'
  | 'BAD_CODE'
  | 'BAD_INVITATION'
  | 'ACCOUNTS_CLOSED'
  | 'GUESTS_OFF'
  | 'EMAIL_TAKEN'
  | 'SERVER_ERROR'
  /** The link dropped before the answer came back. */
  | 'UNCONFIRMED'

export type CommandResult =
  | { ok: true; room: Room }
  | { ok: false; code: RejectionCode; detail?: string }

export interface PlatformConfig {
  maintenance: boolean
  maxCapacity: number
  retentionDays: number
  features: { spectators: boolean }
}
