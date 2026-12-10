/** REST calls and their answers, as the server defines them. See docs/api-contract.md. */
import { useCallback, useEffect, useState, useSyncExternalStore } from 'react'
import { isDemo } from '../mode'
import type { BuzzMode, OrganizerRole, Participation, Permission, Phase, RejectionCode, ScoringRules, TeamPolicy, LeaderboardVisibility } from '../../domain/types'
import type { CreateEventInput, Failure, Outcome } from '../competitionService'

/** The session cookies are sent by the browser; scripts cannot read them. */
export async function request<T>(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, body?: object): Promise<Outcome<{ data: T }>> {
  try {
    const response = await fetch(`/api/v1${path}`, {
      method,
      headers: body && { 'Content-Type': 'application/json' },
      body: body && JSON.stringify(body),
      signal: AbortSignal.timeout(20_000),
    })
    const text = await response.text()
    let data: unknown
    try {
      data = text ? JSON.parse(text) : null
    } catch {
      // A proxy's HTML page. nginx answers this way when one address sends too much.
      return { ok: false, code: response.status === 429 ? 'RATE_LIMITED' : 'SERVICE_UNAVAILABLE' }
    }
    if (response.ok) return { ok: true, data: data as T }
    const error = data as { code?: RejectionCode; detail?: string | null } | null
    // Signed out in another tab, or expired: every page should offer signing in again.
    if (error?.code === 'SIGNED_OUT' && account?.me) void refreshAccount()
    return { ok: false, code: error?.code ?? (response.status === 429 ? 'RATE_LIMITED' : 'SERVICE_UNAVAILABLE'), detail: error?.detail ?? undefined }
  } catch {
    // No network, or a timeout.
    return { ok: false, code: 'SERVICE_UNAVAILABLE' }
  }
}

/** Loads one thing for a page. An answer that arrives after the path has changed is ignored. */
export function useLoad<T>(path: string | null) {
  const [state, setState] = useState<{ path: string | null; data: T | null; failure: Failure | null }>({ path: null, data: null, failure: null })
  const [round, setRound] = useState(0)
  useEffect(() => {
    if (!path) return
    let current = true
    void request<T>('GET', path).then((result) => {
      if (current) setState({ path, data: result.ok ? result.data : null, failure: result.ok ? null : result })
    })
    return () => {
      current = false
    }
  }, [path, round])
  // While a new path loads, the old data stays on screen so the page does not flash.
  return { data: state.data, failure: state.path === path ? state.failure : null, loading: state.path !== path, reload: useCallback(() => setRound((n) => n + 1), []) }
}

// ---- Account ----

export interface AccountState {
  me: { email: string; name: string; admin: boolean } | null
  registration: 'open' | 'invite' | 'closed'
  guestRooms: boolean
  maintenance: boolean
  maxCapacity: number
  guestRetentionDays: number
  ownerRetentionDays: number
}

let account: AccountState | null = null
let asked = false
let failed = false
const listeners = new Set<() => void>()

/** Call after signing in or out. */
export async function refreshAccount() {
  asked = true
  const result = await request<AccountState>('GET', '/account')
  if (result.ok) account = result.data
  else asked = false
  failed = !result.ok
  listeners.forEach((l) => l())
}

const subscribe = (listener: () => void) => {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** Null until the server has answered once. Only decides what to show; the server decides what is allowed. */
export function useAccount(): AccountState | null {
  useEffect(() => {
    if (!asked && !isDemo) void refreshAccount()
  }, [])
  return useSyncExternalStore(subscribe, () => account)
}

/** True when the last try to reach the server failed. */
export const useAccountFailed = () => useSyncExternalStore(subscribe, () => failed)

// ---- Event setups ----

export interface RoomSetup {
  name: string
  capacity: number
  lateJoin: boolean
  requireApproval: boolean
  passcode: string
  leaderboard: LeaderboardVisibility
  spectators: boolean
  questionSeconds: number
  answerSeconds: number
  questions: number
  scoring: ScoringRules
  participation: Participation
  selfSelectTeams: boolean
  teamNames: string[]
  stages: { name: string; mode: BuzzMode; scoring: ScoringRules; questions: number; qualifyCount: number; teamPolicy: TeamPolicy; captureMs: number }[]
}

export interface Template {
  id: string
  name: string
  config: RoomSetup
  updatedAt: number
}

export const toSetup = ({ config, stages, teamNames }: CreateEventInput): RoomSetup => ({
  name: config.name,
  capacity: config.capacity,
  lateJoin: config.lateJoin,
  requireApproval: config.requireApproval,
  passcode: config.passcode,
  leaderboard: config.leaderboard,
  spectators: config.spectators,
  questionSeconds: config.questionSeconds,
  answerSeconds: config.answerSeconds,
  questions: stages[0].questions,
  scoring: stages[0].scoring,
  participation: config.participation,
  selfSelectTeams: config.selfSelectTeams,
  teamNames: config.participation === 'team' ? teamNames : [],
  stages: stages.map((s) => ({
    name: s.name,
    mode: s.mode,
    scoring: s.scoring,
    questions: s.questions,
    qualifyCount: s.advance,
    teamPolicy: s.teamPolicy ?? config.teamPolicy,
    captureMs: s.captureWindowMs ?? config.captureWindowMs,
  })),
})

// ---- Workspace ----

export interface OwnedRoom {
  code: string
  name: string
  status: 'lobby' | 'live' | 'finished' | 'suspended'
  createdAt: number
  expiresAt: number
  players: number
  participation: Participation
  stages: number
  mode: BuzzMode
}

export interface Cohost {
  id: string
  name: string
  role: OrganizerRole
  permissions: Permission[]
  accepted: boolean
  /** Null once the link has been used. */
  inviteExpiresAt: number | null
}

// ---- Reports and replay ----

/** `participantId` holds the contestant: a team in a team event. */
export interface Row {
  participantId: string
  name: string
  score: number
  rank: number
  tied: boolean
}
export const toStandings = (rows: Row[]) => rows.map(({ participantId, ...row }) => ({ ...row, contestantId: participantId, members: 1 }))

export interface Counts {
  buzzes: number
  correct: number
  partial: number
  incorrect: number
  passed: number
  voided: number
  answered: number
}

export interface LedgerLine {
  seq: number
  at: number
  stageId: string
  question: number
  contestantId: string
  contestant: string
  participant: string | null
  action: string
  delta: number
  note: string
  by: string
  reversesSeq: number | null
}

export interface Report {
  event: { code: string; name: string; status: string; participation: Participation; createdAt: number; startedAt: number | null; finishedAt: number | null; registered: number; competing: number }
  totals: { questionsOpened: number; questionsAnswered: number; buzzes: number; correct: number; partial: number; incorrect: number; passed: number; voided: number; notReached: number; adjustments: number; reversals: number }
  stages: { id: string; name: string; mode: BuzzMode; status: string; planned: number; opened: number; standings: Row[] }[]
  standings: Row[]
  people: { id: string; name: string; status: string; team: string | null; counts: Counts; points: number }[]
  tallies: { contestantId: string; all: Counts; byStage: Record<string, Counts> }[]
  ledger: LedgerLine[]
  answers: { at: number; stageId: string; question: number; attempt: number; mode: BuzzMode; position: number; participant: string; contestant: string; offsetMs: number; result: string | null; points: number | null; undone: boolean; judgedBy: string | null; outcome: string | null }[]
  complete: boolean
  truncated: boolean
}

export interface TimelineLine {
  seq: number
  at: number
  kind: string
  data: { text: string; by: string; question: number; attempt: number; phase: Phase; practice: boolean }
}
export interface Timeline {
  lines: TimelineLine[]
  from: number
  total: number
  pageSize: number
  complete: boolean
}
export interface Moment {
  line: TimelineLine
  stage: string | null
  standings: Row[]
  presses: { position: number; name: string; contestant: string; offsetMs: number; result: string | null }[]
  /** Team membership at this moment is partly today's: it changed before the server recorded which team. */
  partial?: boolean
}
