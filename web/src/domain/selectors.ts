/** Pure derivations from a Room. Safe to reuse against server snapshots. */
import type { Buzz, Participant, Room, ScoreEntry, Stage, Standing, Team } from './types'

export const activeStage = (room: Room): Stage =>
  room.stages.find((s) => s.id === room.activeStageId) ?? room.stages[0]

export const participantById = (room: Room, id: string): Participant | undefined =>
  room.participants.find((p) => p.id === id)

export const teamById = (room: Room, id: string | null): Team | undefined =>
  id ? room.teams.find((t) => t.id === id) : undefined

export const isTeamEvent = (room: Room) => room.config.participation === 'team'

/** The thing that holds a score: a team, or a person in individual events. */
export const contestantIdOf = (room: Room, p: Participant): string | null =>
  isTeamEvent(room) ? p.teamId : p.id

export function contestantName(room: Room, contestantId: string): string {
  if (isTeamEvent(room)) return teamById(room, contestantId)?.name ?? 'Removed team'
  return participantById(room, contestantId)?.name ?? 'Removed player'
}

export const activeParticipants = (room: Room) => room.participants.filter((p) => p.status === 'active')

export const pendingParticipants = (room: Room) => room.participants.filter((p) => p.status === 'pending')

export const connectedCount = (room: Room) =>
  activeParticipants(room).filter((p) => p.connection === 'connected').length

export type Ineligibility =
  | 'removed'
  | 'pending'
  | 'suspended'
  | 'no-team'
  | 'not-qualified'
  | 'not-captain'
  | 'not-selected'
  | 'already-attempted'

export function ineligibility(room: Room, participantId: string): Ineligibility | null {
  const p = participantById(room, participantId)
  if (!p || p.status === 'removed') return 'removed'
  if (p.status === 'pending') return 'pending'
  if (p.status === 'suspended') return 'suspended'
  const contestant = contestantIdOf(room, p)
  if (!contestant) return 'no-team'
  const stage = activeStage(room)
  if (!room.round.practice && stage.eligible && !stage.eligible.includes(contestant)) return 'not-qualified'
  if (isTeamEvent(room)) {
    const team = teamById(room, p.teamId)
    if (room.config.teamPolicy === 'captain' && team?.captainId !== p.id) return 'not-captain'
    if (room.config.teamPolicy === 'selected' && team?.selectedId !== p.id) return 'not-selected'
  }
  if (room.round.excluded.includes(contestant)) return 'already-attempted'
  return null
}

export function ineligibilityReason(room: Room, participantId: string, reason: Ineligibility): string {
  const p = participantById(room, participantId)
  const team = teamById(room, p?.teamId ?? null)
  const nameOf = (id: string | null | undefined) => (id ? participantById(room, id)?.name : undefined)
  switch (reason) {
    case 'removed':
      return 'You are no longer in this event.'
    case 'pending':
      return 'The host has not approved you yet.'
    case 'suspended':
      return 'The host has paused your buzzer.'
    case 'no-team':
      return 'You need a team first. The host will add you to one.'
    case 'not-qualified':
      return 'This stage is for qualified contestants only.'
    case 'not-captain':
      return `Only your captain${nameOf(team?.captainId) ? `, ${nameOf(team?.captainId)},` : ''} can buzz.`
    case 'not-selected':
      return nameOf(team?.selectedId)
        ? `${nameOf(team?.selectedId)} is buzzing for your team this round.`
        : 'The host has not picked your team’s buzzer yet.'
    case 'already-attempted':
      return team && isTeamEvent(room)
        ? 'Your team already tried this question.'
        : 'You already tried this question.'
  }
}

export const eligibleParticipants = (room: Room) =>
  activeParticipants(room).filter((p) => ineligibility(room, p.id) === null)

export interface StandingsOptions {
  stageId?: string
  /** Only count entries up to this log sequence number (replay). */
  uptoSeq?: number
}

export function contestantIds(room: Room): string[] {
  if (isTeamEvent(room)) return room.teams.map((t) => t.id)
  return room.participants.filter((p) => p.status === 'active' || p.status === 'suspended').map((p) => p.id)
}

export function standings(room: Room, options: StandingsOptions = {}): Standing[] {
  if (options.stageId && room.stageBoards) return room.stageBoards[options.stageId] ?? []
  if (room.standings) return room.standings
  const totals = new Map<string, number>()
  for (const id of contestantIds(room)) totals.set(id, 0)
  for (const e of room.scores) {
    if (options.stageId && e.stageId !== options.stageId) continue
    if (options.uptoSeq !== undefined && e.seq > options.uptoSeq) continue
    if (totals.has(e.contestantId)) totals.set(e.contestantId, totals.get(e.contestantId)! + e.delta)
  }
  const rows = [...totals].map(([contestantId, score]) => ({
    contestantId,
    score,
    name: contestantName(room, contestantId),
    members: isTeamEvent(room)
      ? activeParticipants(room).filter((p) => p.teamId === contestantId).length
      : 1,
  }))
  rows.sort((a, b) => b.score - a.score || a.name.localeCompare(b.name))
  return rows.map((row) => {
    const rank = rows.findIndex((r) => r.score === row.score) + 1
    const tied = rows.filter((r) => r.score === row.score).length > 1
    return { ...row, rank, tied }
  })
}

/** Whether the room and players may see scores. The host always can. */
export const scoresHidden = (room: Room) =>
  room.display.hideScores || room.display.scene === 'hidden' || (room.phase !== 'finished' &&
  (room.config.leaderboard === 'hidden' ||
    (room.config.leaderboard === 'between-rounds' && ['armed', 'capturing', 'answering'].includes(room.phase))))

export const anyPoints = (room: Room) => (room.standings ? room.standings.some((s) => s.score !== 0) : room.scores.length > 0)

export const answeringBuzz = (room: Room): Buzz | undefined =>
  room.round.buzzes.find((b) => b.state === 'answering')

/** The buzz the round is about: whoever is answering, else the last one judged. */
export const featuredBuzz = (room: Room): Buzz | undefined =>
  answeringBuzz(room) ??
  [...room.round.buzzes].reverse().find((b) => b.state !== 'queued' && b.state !== 'skipped')

export function buzzLabel(room: Room, buzz: Buzz): { name: string; team: string | null } {
  const p = participantById(room, buzz.participantId)
  const name = p?.name ?? 'Removed player'
  const team = isTeamEvent(room) ? (buzz.contestantName ?? teamById(room, buzz.contestantId)?.name ?? null) : null
  return { name, team }
}

export const reversedIds = (scores: ScoreEntry[]) =>
  new Set(scores.flatMap((s) => [s.reverses, s.reversed ? s.id : null]).filter((id): id is string => !!id))

/** The live server names it, since its desk holds only recent entries; the demonstration works it out. */
export const lastUndoable = (room: Room): ScoreEntry | undefined => {
  if (room.undoable !== undefined) return room.undoable ?? undefined
  const reversed = reversedIds(room.scores)
  return [...room.scores].reverse().find((s) => s.action !== 'undo' && !reversed.has(s.id))
}

export const signed = (n: number) => (n > 0 ? `+${n}` : n < 0 ? `−${Math.abs(n)}` : '0')

export const formatClock = (ms: number) => {
  const total = Math.max(0, Math.ceil(ms / 1000))
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`
}

export const timerRemaining = (room: Room, now: number) =>
  !room.timer ? 0 : room.timer.endsAt ? Math.max(0, room.timer.endsAt - now) : room.timer.remainingMs

export const MODE_LABEL = { classic: 'Classic buzzer', ranked: 'Ranked buzzer', rebound: 'Rebound' } as const

/** Hosts may run past the planned count, so never say "12 of 10". */
export const questionLabel = (question: number, planned: number) =>
  question <= planned ? `Question ${question} of ${planned}` : `Question ${question} (${planned} planned)`

export const hasMoreStages = (room: Room) => room.stages.slice(room.stages.findIndex((s) => s.id === room.activeStageId) + 1).some((s) => s.status === 'upcoming')
