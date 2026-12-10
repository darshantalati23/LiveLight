import { describe, expect, it } from 'vitest'
import { apply, createRoom, DEFAULT_CONFIG, makeStage } from './engine'
import { ineligibility, standings } from './selectors'
import type { Actor, Command, EventConfig, RejectionCode, Room, Stage } from './types'

const host: Actor = { kind: 'host', id: 'host', name: 'Host' }
const as = (id: string): Actor => ({ kind: 'participant', id, name: id })

function table(config: Partial<EventConfig> = {}, stage: Partial<Stage> = {}, players = ['ann', 'bo', 'cy']) {
  let now = 1_000
  let room: Room = createRoom({
    code: 'TEST1',
    config: { ...DEFAULT_CONFIG, name: 'Test', ...config },
    stages: [makeStage('st1', 'Main', stage), makeStage('st2', 'Final')],
    teamNames: ['Red', 'Blue'],
    hostName: 'Host',
    recoveryKey: 'K',
    now,
  })
  const send = (cmd: Command, actor: Actor = host, wait = 100): RejectionCode | 'ok' => {
    now += wait
    const result = apply(room, cmd, actor, now)
    if (!result.ok) return result.code
    room = result.room
    return 'ok'
  }
  players.forEach((id) => send({ type: 'join', participantId: id, name: id }, as(id)))
  const buzz = (id: string, wait?: number) =>
    send({ type: 'buzz', participantId: id, question: room.round.question, attempt: room.round.attempt }, as(id), wait)
  const judge = (id: string, result: 'correct' | 'incorrect' | 'partial' | 'void' | 'pass', actor: Actor = host) =>
    send({ type: 'judge', result, participantId: id, question: room.round.question, attempt: room.round.attempt }, actor)
  return { send, buzz, judge, get room() { return room } }
}

const score = (room: Room, id: string) => standings(room).find((s) => s.contestantId === id)!.score

describe('classic round', () => {
  it('runs arm, first buzz wins, judge, score, next question', () => {
    const t = table()
    expect(t.send({ type: 'event.start' })).toBe('ok')
    expect(t.buzz('ann')).toBe('BUZZER_CLOSED')
    expect(t.send({ type: 'round.arm' })).toBe('ok')
    expect(t.buzz('bo')).toBe('ok')
    expect(t.buzz('ann')).toBe('BEATEN')
    expect(t.judge('bo', 'correct')).toBe('ok')
    expect(score(t.room, 'bo')).toBe(10)
    expect(t.room.phase).toBe('resolved')
    expect(t.send({ type: 'round.next' })).toBe('ok')
    expect(t.room.round.question).toBe(2)
    expect(t.send({ type: 'event.finish' })).toBe('ok')
    expect(t.room.status).toBe('finished')
  })

  it('never scores the same answer twice', () => {
    const t = table()
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.buzz('ann')
    expect(t.judge('ann', 'correct')).toBe('ok')
    expect(t.judge('ann', 'correct')).toBe('ALREADY_DONE')
    expect(score(t.room, 'ann')).toBe(10)
  })

  it('rejects a buzz aimed at an earlier round', () => {
    const t = table()
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    expect(t.send({ type: 'buzz', participantId: 'ann', question: 0, attempt: 1 }, as('ann'))).toBe('STALE_ROUND')
  })
})

describe('rebound', () => {
  it('keeps the question, advances the attempt and excludes who already tried', () => {
    const t = table({}, { mode: 'rebound' })
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.buzz('ann')
    t.judge('ann', 'incorrect')
    expect(score(t.room, 'ann')).toBe(-5)
    expect(t.send({ type: 'round.reopen' })).toBe('ok')
    expect(t.room.round).toMatchObject({ question: 1, attempt: 2 })
    expect(ineligibility(t.room, 'ann')).toBe('already-attempted')
    expect(t.buzz('ann')).toBe('NOT_ELIGIBLE')
    expect(t.buzz('bo')).toBe('ok')
  })

  it('refuses to reopen when nobody is left', () => {
    const t = table({}, {}, ['ann'])
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.buzz('ann')
    t.judge('ann', 'incorrect')
    expect(t.send({ type: 'round.reopen' })).toBe('NO_ELIGIBLE')
  })
})

describe('ranked', () => {
  it('queues buzzes inside the capture window and passes to the next on a miss', () => {
    const t = table({ captureWindowMs: 1000 }, { mode: 'ranked' })
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.buzz('ann')
    expect(t.buzz('bo', 300)).toBe('ok')
    expect(t.buzz('cy', 2000)).toBe('BEATEN')
    t.judge('ann', 'incorrect')
    expect(t.room.phase).toBe('answering')
    expect(t.room.round.buzzes[1].state).toBe('answering')
  })

  // LL-006: the same rules as the server's RoundService.
  it('passes to the next on a pass, and a void closes the queue', () => {
    const t = table({ captureWindowMs: 1000 }, { mode: 'ranked' })
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.buzz('ann')
    t.buzz('bo', 100)
    t.buzz('cy', 200)
    t.judge('ann', 'pass')
    expect(t.room.round.buzzes[1].state).toBe('answering')
    t.judge('bo', 'void')
    expect(t.room.phase).toBe('resolved')
    expect(t.room.round.buzzes[2].state).not.toBe('answering')
  })
})

describe('teams', () => {
  it('lets only the captain buzz under the captain policy', () => {
    const t = table({ participation: 'team', teamPolicy: 'captain', selfSelectTeams: true }, {}, [])
    for (const id of ['ann', 'bo']) t.send({ type: 'join', participantId: id, name: id, teamId: 't1' }, as(id))
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    expect(ineligibility(t.room, 'bo')).toBe('not-captain')
    expect(t.buzz('ann')).toBe('ok')
  })
})

describe('practice', () => {
  it('works from the lobby, scores nothing and is flagged in history', () => {
    const t = table()
    expect(t.send({ type: 'round.arm', practice: true })).toBe('ok')
    t.buzz('ann')
    t.judge('ann', 'correct')
    expect(t.room.scores).toHaveLength(0)
    expect(t.room.log.find((l) => l.kind === 'judge')?.practice).toBe(true)
    t.send({ type: 'round.next' })
    expect(t.room).toMatchObject({ phase: 'lobby', round: { question: 1, practice: false } })
  })
})

describe('scoring history', () => {
  it('undo appends a reversal and keeps the original', () => {
    const t = table()
    t.send({ type: 'score.adjust', contestantId: 'ann', delta: 7, action: 'bonus', note: '' })
    t.send({ type: 'score.undo' })
    expect(t.room.scores).toHaveLength(2)
    expect(score(t.room, 'ann')).toBe(0)
    expect(t.send({ type: 'score.undo' })).toBe('NOT_ALLOWED_NOW')
  })

  it('shares ranks on ties', () => {
    const t = table()
    t.send({ type: 'score.adjust', contestantId: 'ann', delta: 10, action: 'bonus', note: '' })
    t.send({ type: 'score.adjust', contestantId: 'bo', delta: 5, action: 'bonus', note: '' })
    t.send({ type: 'score.adjust', contestantId: 'cy', delta: 5, action: 'bonus', note: '' })
    expect(standings(t.room).map((s) => s.rank)).toEqual([1, 2, 2])
  })
})

describe('entry and permissions', () => {
  it('reports why a join was refused', () => {
    const t = table({ capacity: 3 })
    expect(t.send({ type: 'join', participantId: 'di', name: 'di' }, as('di'))).toBe('ROOM_FULL')
    const open = table({ passcode: 'tiger' }, {}, [])
    expect(open.send({ type: 'join', participantId: 'di', name: 'di', passcode: 'x' }, as('di'))).toBe('BAD_PASSCODE')
    expect(open.send({ type: 'join', participantId: 'di', name: 'di', passcode: 'tiger' }, as('di'))).toBe('ok')
    expect(open.send({ type: 'join', participantId: 'ed', name: 'DI', passcode: 'tiger' }, as('ed'))).toBe('NAME_TAKEN')
  })

  it('limits a scorekeeper to scoring', () => {
    const t = table()
    t.send({
      type: 'organizer.invite',
      organizer: { id: 'm1', name: 'Mo', role: 'scorekeeper', permissions: ['adjudicate', 'award'], token: 'tk' },
    })
    const mo: Actor = { kind: 'moderator', id: 'm1', name: 'Mo' }
    t.send({ type: 'event.start' })
    expect(t.send({ type: 'round.arm' }, mo)).toBe('UNAUTHORIZED')
    expect(t.send({ type: 'event.finish' }, mo)).toBe('UNAUTHORIZED')
    expect(t.send({ type: 'score.adjust', contestantId: 'ann', delta: 1, action: 'bonus', note: '' }, mo)).toBe('ok')
    expect(t.send({ type: 'score.adjust', contestantId: 'ann', delta: 1, action: 'correction', note: '' }, mo)).toBe('UNAUTHORIZED')
  })

  it('lets only the server report the host as away', () => {
    const t = table()
    expect(t.send({ type: 'host.presence', away: true })).toBe('UNAUTHORIZED')
    expect(t.send({ type: 'host.presence', away: true }, { kind: 'system', id: 'sys', name: 'System' })).toBe('ok')
    expect(t.room.hostAway).toBe(true)
  })

  it('stops a participant acting for someone else', () => {
    const t = table()
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    expect(t.send({ type: 'buzz', participantId: 'bo', question: 1, attempt: 1 }, as('ann'))).toBe('UNAUTHORIZED')
  })
})

describe('stages and timers', () => {
  it('carries only qualifiers into the next stage', () => {
    const t = table()
    t.send({ type: 'event.start' })
    expect(t.send({ type: 'stage.complete', qualifiers: ['ann'] })).toBe('ok')
    expect(ineligibility(t.room, 'bo')).toBe('not-qualified')
    expect(ineligibility(t.room, 'ann')).toBeNull()
  })

  it('holds the timer while paused and closes the round on expiry', () => {
    const t = table({ questionSeconds: 10 })
    t.send({ type: 'event.start' })
    t.send({ type: 'round.arm' })
    t.send({ type: 'event.pause', paused: true }, host, 4000)
    expect(t.room.timer).toMatchObject({ endsAt: null, remainingMs: 6000 })
    t.send({ type: 'event.pause', paused: false }, host, 60_000)
    const endsAt = t.room.timer!.endsAt!
    const system: Actor = { kind: 'system', id: 'sys', name: 'System' }
    expect(t.send({ type: 'timer.expire', endsAt }, system, 7000)).toBe('ok')
    expect(t.room.round.outcome).toBe('unanswered')
  })
})
