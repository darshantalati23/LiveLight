/**
 * Reference rules for a server-authoritative competition. Pure: every change is
 * (room, command, actor, now) -> result. The mock service runs it in the browser;
 * the production backend must own the same decisions.
 */
import {
  activeParticipants,
  activeStage,
  contestantIdOf,
  contestantName,
  eligibleParticipants,
  ineligibility,
  lastUndoable,
  participantById,
  signed,
  teamById,
} from './selectors'
import type {
  Actor,
  Buzz,
  Command,
  CommandResult,
  EventConfig,
  LogEntry,
  LogKind,
  Permission,
  RejectionCode,
  Room,
  ScoreAction,
  ScoringRules,
  Stage,
} from './types'

export const DEFAULT_SCORING: ScoringRules = { correct: 10, incorrect: -5, partial: 5 }

export const DEFAULT_CONFIG: EventConfig = {
  name: '',
  participation: 'individual',
  capacity: 100,
  lateJoin: true,
  requireApproval: false,
  passcode: '',
  teamPolicy: 'any',
  selfSelectTeams: true,
  leaderboard: 'live',
  spectators: true,
  questionSeconds: 0,
  answerSeconds: 0,
  captureWindowMs: 3000,
}

export const makeStage = (id: string, name: string, over: Partial<Stage> = {}): Stage => ({
  id,
  name,
  mode: 'classic',
  questions: 10,
  scoring: { ...DEFAULT_SCORING },
  status: 'upcoming',
  advance: 0,
  eligible: null,
  ...over,
})

const emptyRound = (question: number) => ({
  question,
  attempt: 1,
  openedAt: null,
  captureEndsAt: null,
  buzzes: [] as Buzz[],
  excluded: [] as string[],
  outcome: null,
  practice: false,
})

export interface NewRoomInput {
  code: string
  config: EventConfig
  stages: Stage[]
  teamNames: string[]
  hostName: string
  recoveryKey: string
  now: number
  sample?: boolean
}

export function createRoom(input: NewRoomInput): Room {
  const stages = input.stages.map((s) => ({ ...s }))
  return {
    code: input.code,
    config: input.config,
    status: 'open',
    phase: 'lobby',
    paused: false,
    locked: false,
    stages,
    activeStageId: stages[0].id,
    participants: [],
    teams: input.config.participation === 'team'
      ? input.teamNames.map((name, i) => ({ id: `t${i + 1}`, name, captainId: null, selectedId: null }))
      : [],
    round: emptyRound(1),
    timer: null,
    scores: [],
    log: [],
    display: { scene: 'auto', announcement: '', hideScores: false },
    organizers: [],
    hostName: input.hostName,
    recoveryKey: input.recoveryKey,
    createdAt: input.now,
    startedAt: null,
    finishedAt: null,
    seq: 0,
    sample: input.sample ?? false,
  }
}

/** Permission a moderator needs. Commands not listed are host-only. */
const MODERATOR_NEEDS: Partial<Record<Command['type'], Permission>> = {
  'participant.status': 'participants',
  'participant.rename': 'participants',
  'participant.team': 'teams',
  'team.create': 'teams',
  'team.rename': 'teams',
  'team.remove': 'teams',
  'team.role': 'teams',
  'entries.lock': 'participants',
  'event.start': 'rounds',
  'event.pause': 'rounds',
  'round.arm': 'rounds',
  'round.close': 'rounds',
  'round.reopen': 'rounds',
  'round.next': 'rounds',
  'timer.start': 'rounds',
  'timer.toggle': 'rounds',
  'timer.add': 'rounds',
  judge: 'adjudicate',
  'score.adjust': 'award',
  'score.undo': 'correct',
  'stage.add': 'settings',
  'stage.update': 'settings',
  'stage.remove': 'settings',
  'stage.complete': 'settings',
  'config.update': 'settings',
  'display.set': 'display',
}

function authorised(room: Room, cmd: Command, actor: Actor): boolean {
  switch (actor.kind) {
    case 'host':
      return cmd.type !== 'room.suspend' && cmd.type !== 'host.presence'
    case 'admin':
      return cmd.type === 'room.suspend'
    case 'system':
      return cmd.type === 'timer.expire' || cmd.type === 'presence' || cmd.type === 'host.presence'
    case 'participant':
      if (cmd.type === 'organizer.accept') return true
      return (
        (cmd.type === 'join' || cmd.type === 'presence' || cmd.type === 'ready' || cmd.type === 'buzz') &&
        cmd.participantId === actor.id
      )
    case 'moderator': {
      const organizer = room.organizers.find((o) => o.id === actor.id)
      if (!organizer) return false
      let needed = MODERATOR_NEEDS[cmd.type]
      if (cmd.type === 'score.adjust' && cmd.action === 'correction') needed = 'correct'
      return !!needed && organizer.permissions.includes(needed)
    }
  }
}

const fail = (code: RejectionCode, detail?: string): CommandResult => ({ ok: false, code, detail })

export function apply(source: Room, cmd: Command, actor: Actor, now: number): CommandResult {
  if (!authorised(source, cmd, actor)) return fail('UNAUTHORIZED')
  if (source.status === 'expired') return fail('EXPIRED')
  if (source.status === 'suspended' && cmd.type !== 'room.suspend') return fail('SUSPENDED')
  if (source.status === 'finished' && !['room.suspend', 'presence', 'display.set', 'score.adjust', 'score.undo'].includes(cmd.type))
    return fail('FINISHED')

  const room = structuredClone(source)
  const done = (): CommandResult => ({ ok: true, room })

  const log = (kind: LogKind, text: string, extra: Pick<LogEntry, 'participantId' | 'contestantId' | 'result' | 'position'> = {}) => {
    room.seq += 1
    room.log.push({
      ...extra,
      practice: room.round.practice || undefined,
      seq: room.seq,
      at: now,
      kind,
      text,
      by: actor.name,
      stageId: room.activeStageId,
      question: room.round.question,
      attempt: room.round.attempt,
      phase: room.phase,
    })
  }

  const score = (contestantId: string, delta: number, action: ScoreAction, note: string, reverses: string | null = null) => {
    room.seq += 1
    room.scores.push({
      id: `s${room.seq}`,
      seq: room.seq,
      contestantId,
      stageId: room.activeStageId,
      question: room.round.question,
      delta,
      action,
      note,
      by: actor.name,
      at: now,
      reverses,
    })
  }

  const startTimer = (kind: 'question' | 'answer', seconds: number) => {
    room.timer = seconds > 0 ? { kind, totalMs: seconds * 1000, endsAt: now + seconds * 1000, remainingMs: seconds * 1000 } : null
  }

  const holdTimer = () => {
    if (room.timer?.endsAt) {
      room.timer.remainingMs = Math.max(0, room.timer.endsAt - now)
      room.timer.endsAt = null
    }
  }

  const openBuzzer = (practice: boolean) => {
    room.round.practice = practice
    room.round.openedAt = now
    room.round.captureEndsAt = null
    room.round.buzzes = []
    room.round.outcome = null
    room.phase = 'armed'
    startTimer('question', room.config.questionSeconds)
  }

  const resolve = (outcome: Room['round']['outcome']) => {
    for (const b of room.round.buzzes) if (b.state === 'queued') b.state = 'skipped'
    room.round.outcome = outcome
    room.round.captureEndsAt = null
    room.phase = 'resolved'
    room.timer = null
  }

  switch (cmd.type) {
    case 'team.select':
    case 'stage.save':
    case 'stage.advance':
    case 'stage.close':
      return fail('NOT_ALLOWED_NOW')
    case 'join': {
      const existing = participantById(room, cmd.participantId)
      if (existing) {
        if (existing.status === 'removed') return fail('REMOVED')
        existing.connection = 'connected'
        return done()
      }
      if (room.locked) return fail('REGISTRATION_CLOSED')
      if (room.startedAt && !room.config.lateJoin) return fail('REGISTRATION_CLOSED', 'Late joining is switched off')
      if (room.config.passcode && cmd.passcode !== room.config.passcode) return fail('BAD_PASSCODE')
      const seats = room.participants.filter((p) => p.status !== 'removed').length
      if (seats >= room.config.capacity) return fail('ROOM_FULL')
      const name = cmd.name.trim().replace(/\s+/g, ' ')
      if (name.length < 2 || name.length > 24) return fail('NAME_INVALID')
      const taken = room.participants.some((p) => p.status !== 'removed' && p.name.toLowerCase() === name.toLowerCase())
      if (taken) return fail('NAME_TAKEN')
      let teamId: string | null = null
      if (room.config.participation === 'team') {
        if (room.config.selfSelectTeams && cmd.teamId && teamById(room, cmd.teamId)) teamId = cmd.teamId
        else if (cmd.demo && room.teams.length) teamId = room.teams[seats % room.teams.length].id
      }
      room.participants.push({
        id: cmd.participantId,
        name,
        teamId,
        status: room.config.requireApproval ? 'pending' : 'active',
        connection: 'connected',
        ready: false,
        demo: !!cmd.demo,
        joinedAt: now,
      })
      const team = teamById(room, teamId)
      if (team && !team.captainId) {
        team.captainId = cmd.participantId
        team.selectedId = cmd.participantId
      }
      log('people', `${name} joined`)
      return done()
    }

    case 'presence': {
      const p = participantById(room, cmd.participantId)
      if (!p) return fail('NOT_FOUND')
      if (p.connection === cmd.connection) return done()
      p.connection = cmd.connection
      if (room.startedAt) log('connection', `${p.name} ${cmd.connection === 'connected' ? 'reconnected' : cmd.connection}`)
      return done()
    }

    case 'host.presence': {
      if (!!room.hostAway === cmd.away) return done()
      room.hostAway = cmd.away
      log('connection', cmd.away ? 'Host connection interrupted' : 'Host reconnected')
      return done()
    }

    case 'ready': {
      const p = participantById(room, cmd.participantId)
      if (!p) return fail('NOT_FOUND')
      p.ready = cmd.ready
      return done()
    }

    case 'participant.status': {
      for (const id of cmd.ids) {
        const p = participantById(room, id)
        if (!p || p.status === cmd.status) continue
        const was = p.status
        p.status = cmd.status
        if (cmd.status === 'removed') {
          for (const t of room.teams) {
            if (t.captainId === id) t.captainId = null
            if (t.selectedId === id) t.selectedId = null
          }
        }
        const verb =
          cmd.status === 'removed' ? (was === 'pending' ? 'declined' : 'removed')
          : cmd.status === 'suspended' ? 'suspended'
          : was === 'pending' ? 'approved' : 'restored'
        log('people', `${p.name} ${verb}`)
      }
      return done()
    }

    case 'participant.rename': {
      const p = participantById(room, cmd.id)
      if (!p) return fail('NOT_FOUND')
      const name = cmd.name.trim()
      if (name.length < 2 || name.length > 24) return fail('NAME_INVALID')
      if (room.participants.some((o) => o.id !== p.id && o.status !== 'removed' && o.name.toLowerCase() === name.toLowerCase()))
        return fail('NAME_TAKEN')
      log('people', `${p.name} renamed to ${name}`)
      p.name = name
      return done()
    }

    case 'participant.team': {
      if (cmd.teamId && !teamById(room, cmd.teamId)) return fail('NOT_FOUND')
      for (const id of cmd.ids) {
        const p = participantById(room, id)
        if (!p || p.teamId === cmd.teamId) continue
        const old = teamById(room, p.teamId)
        if (old?.captainId === id) old.captainId = null
        if (old?.selectedId === id) old.selectedId = null
        p.teamId = cmd.teamId
        const team = teamById(room, cmd.teamId)
        if (team && !team.captainId) team.captainId = id
        if (team && !team.selectedId) team.selectedId = id
      }
      log('people', `${cmd.ids.length} moved to ${teamById(room, cmd.teamId)?.name ?? 'no team'}`)
      return done()
    }

    case 'team.create': {
      const name = cmd.name.trim()
      if (!name) return fail('NAME_INVALID', 'A team needs a name')
      if (room.teams.some((t) => t.name.toLowerCase() === name.toLowerCase())) return fail('NAME_TAKEN')
      room.seq += 1
      room.teams.push({ id: `t${room.seq}x`, name, captainId: null, selectedId: null })
      log('people', `Team ${name} created`)
      return done()
    }

    case 'team.rename': {
      const team = teamById(room, cmd.id)
      if (!team || !cmd.name.trim()) return fail('NOT_FOUND')
      team.name = cmd.name.trim()
      return done()
    }

    case 'team.remove': {
      if (room.scores.some((s) => s.contestantId === cmd.id))
        return fail('NOT_ALLOWED_NOW', 'This team has a score history and can’t be removed')
      room.teams = room.teams.filter((t) => t.id !== cmd.id)
      for (const p of room.participants) if (p.teamId === cmd.id) p.teamId = null
      return done()
    }

    case 'team.role': {
      const team = teamById(room, cmd.id)
      if (!team) return fail('NOT_FOUND')
      if (cmd.role === 'captain') team.captainId = cmd.participantId
      else team.selectedId = cmd.participantId
      return done()
    }

    case 'entries.lock': {
      room.locked = cmd.locked
      log('event', cmd.locked ? 'Entries locked' : 'Entries unlocked')
      return done()
    }

    case 'event.start': {
      if (room.startedAt) return fail('ALREADY_DONE', 'The competition has already started')
      if (activeParticipants(room).length === 0) return fail('NO_ELIGIBLE', 'Nobody has joined yet')
      room.startedAt = now
      room.round = emptyRound(1)
      room.timer = null
      room.phase = 'ready'
      room.stages[0].status = 'active'
      room.activeStageId = room.stages[0].id
      log('event', 'Competition started')
      return done()
    }

    case 'event.finish': {
      if (!room.startedAt) return fail('NOT_ALLOWED_NOW', 'The competition has not started')
      holdTimer()
      room.timer = null
      room.paused = false
      room.phase = 'finished'
      room.status = 'finished'
      room.finishedAt = now
      room.display.scene = 'auto'
      activeStage(room).status = 'completed'
      log('event', 'Competition finished')
      return done()
    }

    case 'event.pause': {
      if (room.paused === cmd.paused) return fail('ALREADY_DONE')
      room.paused = cmd.paused
      if (cmd.paused && room.timer?.endsAt) {
        holdTimer()
        room.timer!.heldByPause = true
      } else if (!cmd.paused && room.timer?.heldByPause) {
        room.timer.endsAt = now + room.timer.remainingMs
        room.timer.heldByPause = false
      }
      log('event', cmd.paused ? 'Event paused' : 'Event resumed')
      return done()
    }

    case 'round.arm': {
      if (room.paused) return fail('PAUSED')
      if (room.phase === 'armed') return fail('ALREADY_DONE', 'The buzzer is already open')
      const practice = !!cmd.practice
      if (!practice && room.phase !== 'ready') return fail('NOT_ALLOWED_NOW')
      if (practice && room.phase !== 'ready' && room.phase !== 'lobby') return fail('NOT_ALLOWED_NOW')
      room.round.excluded = []
      room.round.attempt = 1
      room.round.practice = practice
      if (eligibleParticipants(room).length === 0) return fail('NO_ELIGIBLE')
      openBuzzer(practice)
      log('round', practice ? 'Practice round opened' : `Buzzer opened for question ${room.round.question}`)
      return done()
    }

    case 'round.close': {
      if (room.phase !== 'armed') return fail('NOT_ALLOWED_NOW')
      resolve('unanswered')
      log('round', 'Buzzer closed with no answer')
      return done()
    }

    case 'round.reopen': {
      if (room.paused) return fail('PAUSED')
      if (room.phase !== 'resolved') return fail('NOT_ALLOWED_NOW')
      if (room.round.outcome === 'correct' || room.round.outcome === 'partial')
        return fail('NOT_ALLOWED_NOW', 'This question has been answered')
      room.round.attempt += 1
      if (eligibleParticipants(room).length === 0) return fail('NO_ELIGIBLE')
      openBuzzer(room.round.practice)
      log('round', `Question ${room.round.question} reopened, attempt ${room.round.attempt}`)
      return done()
    }

    case 'round.next': {
      if (room.phase !== 'resolved') return fail('NOT_ALLOWED_NOW')
      const practice = room.round.practice
      room.round = emptyRound(practice ? room.round.question : room.round.question + 1)
      room.timer = null
      room.phase = room.startedAt ? 'ready' : 'lobby'
      log('round', practice ? 'Practice round cleared' : `Moved to question ${room.round.question}`)
      return done()
    }

    case 'buzz': {
      if (room.paused) return fail('PAUSED')
      if (cmd.question !== room.round.question || cmd.attempt !== room.round.attempt) return fail('STALE_ROUND')
      const ranked = activeStage(room).mode === 'ranked'
      const capturing = ranked && room.phase === 'answering' && now <= (room.round.captureEndsAt ?? 0)
      if (room.phase === 'answering' && !capturing) return fail('BEATEN')
      if (room.phase !== 'armed' && !capturing) return fail('BUZZER_CLOSED')
      if (room.round.buzzes.some((b) => b.participantId === cmd.participantId))
        return fail('ALREADY_DONE', 'Your buzz is already in')
      const why = ineligibility(room, cmd.participantId)
      if (why) return fail('NOT_ELIGIBLE')
      const p = participantById(room, cmd.participantId)!
      const contestantId = contestantIdOf(room, p)!
      if (room.round.buzzes.some((b) => b.contestantId === contestantId))
        return fail('ALREADY_DONE', 'Your team’s buzz is already in')
      const offsetMs = now - (room.round.openedAt ?? now)
      const first = room.round.buzzes.length === 0
      room.round.buzzes.push({ participantId: p.id, contestantId, offsetMs, state: first ? 'answering' : 'queued' })
      if (first) {
        room.phase = 'answering'
        room.round.captureEndsAt = ranked ? now + room.config.captureWindowMs : null
        startTimer('answer', room.config.answerSeconds)
      }
      log('buzz', `${p.name} buzzed${first ? ' first' : `, position ${room.round.buzzes.length}`}`, {
        participantId: p.id,
        contestantId,
        position: room.round.buzzes.length,
      })
      return done()
    }

    case 'judge': {
      const target = room.round.buzzes.find((b) => b.participantId === cmd.participantId)
      const sameRound = cmd.question === room.round.question && cmd.attempt === room.round.attempt
      if (!sameRound) return fail('ALREADY_DONE', 'That answer was already settled and the round moved on')
      if (!target) return fail('STALE_ROUND')
      if (target.state !== 'answering')
        return fail('ALREADY_DONE', target.judgedBy ? `${target.judgedBy} already marked this answer ${target.state}` : undefined)
      if (room.paused) return fail('PAUSED')
      const stage = activeStage(room)
      const name = contestantName(room, target.contestantId)
      const points =
        cmd.result === 'void' || cmd.result === 'pass' ? 0 : (cmd.points ?? stage.scoring[cmd.result])
      target.state = cmd.result
      target.judgedBy = actor.name
      target.points = room.round.practice ? 0 : points
      if (!room.round.practice && points !== 0) score(target.contestantId, points, cmd.result as ScoreAction, '')
      if (cmd.result === 'incorrect') room.round.excluded.push(target.contestantId)
      // As on the server (LL-006): a wrong answer or a pass hands the question to the next in the Ranked
      // queue; correct, partial and void settle it, so a void closes the queue.
      const next =
        cmd.result === 'incorrect' || cmd.result === 'pass' ? room.round.buzzes.find((b) => b.state === 'queued') : undefined
      if (next) {
        next.state = 'answering'
        startTimer('answer', room.config.answerSeconds)
      } else {
        resolve(cmd.result)
      }
      // Logged after the transition, so history records the phase it led to.
      log('judge', `${name}: ${cmd.result}${!room.round.practice && points ? ` (${signed(points)})` : ''}`, {
        participantId: target.participantId,
        contestantId: target.contestantId,
        result: cmd.result,
      })
      return done()
    }

    case 'score.adjust': {
      if (!cmd.delta) return fail('NOT_ALLOWED_NOW', 'Enter a number other than zero')
      score(cmd.contestantId, cmd.delta, cmd.action, cmd.note.trim())
      log('score', `${contestantName(room, cmd.contestantId)} ${signed(cmd.delta)} (${cmd.action})`)
      return done()
    }

    case 'score.undo': {
      const last = lastUndoable(room)
      if (!last) return fail('NOT_ALLOWED_NOW', 'There is no scoring action to undo')
      score(last.contestantId, -last.delta, 'undo', `Reverses ${last.action} on question ${last.question}`, last.id)
      log('score', `Undid ${signed(last.delta)} for ${contestantName(room, last.contestantId)}`)
      return done()
    }

    case 'timer.start': {
      if (cmd.kind === 'capture') return fail('NOT_ALLOWED_NOW')
      startTimer(cmd.kind, cmd.seconds)
      return done()
    }

    case 'timer.toggle': {
      if (!room.timer) return fail('NOT_ALLOWED_NOW', 'No timer is set')
      if (room.timer.endsAt) holdTimer()
      else if (room.timer.remainingMs > 0) room.timer.endsAt = now + room.timer.remainingMs
      return done()
    }

    case 'timer.add': {
      if (!room.timer) return fail('NOT_ALLOWED_NOW', 'No timer is set')
      const ms = cmd.seconds * 1000
      room.timer.totalMs = Math.max(1000, room.timer.totalMs + ms)
      if (room.timer.endsAt) room.timer.endsAt = Math.max(now, room.timer.endsAt + ms)
      room.timer.remainingMs = Math.max(0, room.timer.remainingMs + ms)
      return done()
    }

    case 'timer.expire': {
      if (!room.timer?.endsAt || room.timer.endsAt !== cmd.endsAt || now < cmd.endsAt - 50)
        return fail('ALREADY_DONE')
      room.timer.endsAt = null
      room.timer.remainingMs = 0
      if (room.timer.kind === 'question' && room.phase === 'armed') {
        resolve('unanswered')
        log('round', 'Time ran out with no buzz')
      }
      return done()
    }

    case 'stage.add': {
      room.seq += 1
      room.stages.push(makeStage(`st${room.seq}`, cmd.name.trim() || `Stage ${room.stages.length + 1}`, { mode: cmd.mode }))
      return done()
    }

    case 'stage.update': {
      const stage = room.stages.find((s) => s.id === cmd.id)
      if (!stage) return fail('NOT_FOUND')
      if (stage.status === 'completed') return fail('NOT_ALLOWED_NOW', 'A completed stage can’t be changed')
      Object.assign(stage, cmd.patch)
      return done()
    }

    case 'stage.remove': {
      const stage = room.stages.find((s) => s.id === cmd.id)
      if (!stage || stage.status !== 'upcoming' || room.stages.length === 1)
        return fail('NOT_ALLOWED_NOW', 'Only an upcoming stage can be removed')
      room.stages = room.stages.filter((s) => s.id !== cmd.id)
      if (room.activeStageId === cmd.id) room.activeStageId = room.stages[0].id
      return done()
    }

    case 'stage.complete': {
      if (!room.startedAt || (room.phase !== 'ready' && room.phase !== 'resolved'))
        return fail('NOT_ALLOWED_NOW', 'Finish the current round first')
      const current = activeStage(room)
      const next = room.stages.find((s) => s.status === 'upcoming')
      if (!next) return fail('NOT_ALLOWED_NOW', 'This is the last stage')
      current.status = 'completed'
      next.status = 'active'
      next.eligible = cmd.qualifiers
      room.activeStageId = next.id
      room.round = emptyRound(1)
      room.timer = null
      room.phase = 'ready'
      log('event', `${current.name} complete. ${next.name} started`)
      return done()
    }

    case 'display.set': {
      Object.assign(room.display, cmd.patch)
      return done()
    }

    case 'config.update': {
      Object.assign(room.config, cmd.patch)
      return done()
    }

    case 'organizer.invite': {
      room.organizers.push({ ...cmd.organizer, accepted: false })
      log('people', `${cmd.organizer.name} invited as ${cmd.organizer.role}`)
      return done()
    }

    case 'organizer.accept': {
      const organizer = room.organizers.find((o) => o.token === cmd.token)
      if (!organizer) return fail('UNAUTHORIZED', 'This invitation is no longer active')
      organizer.accepted = true
      return done()
    }

    case 'organizer.revoke': {
      room.organizers = room.organizers.filter((o) => o.id !== cmd.id)
      return done()
    }

    case 'room.suspend': {
      holdTimer()
      room.status = cmd.suspended ? 'suspended' : room.finishedAt ? 'finished' : 'open'
      log('event', cmd.suspended ? 'Room suspended by platform' : 'Room restored by platform')
      return done()
    }
  }
}
