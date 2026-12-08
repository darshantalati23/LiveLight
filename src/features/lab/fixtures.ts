/** Rooms driven into particular states by the real engine, for the galleries. */
import { apply, createRoom, DEFAULT_CONFIG, makeStage } from '../../domain/engine'
import type { Actor, Command, EventConfig, Room, Stage } from '../../domain/types'
import { DEMO_NAMES, DEMO_TEAMS } from '../../services/mock/seed'

const HOST: Actor = { kind: 'host', id: 'host', name: 'Host' }
const T0 = 1_700_000_000_000

export const ME = 'fx-0'

type Step = (room: Room) => Room

const run = (command: (r: Room) => Command, actor: Actor = HOST, at = 1000): Step => (room) => {
  const result = apply(room, command(room), actor, T0 + room.seq * 1000 + at)
  return result.ok ? result.room : room
}

export function base(config: Partial<EventConfig> = {}, stage: Partial<Stage> = {}, players = 8): Room {
  let room = createRoom({
    code: 'QUEST',
    config: { ...DEFAULT_CONFIG, name: 'Friday Quiz', ...config },
    stages: [makeStage('st1', 'Main round', stage), makeStage('st2', 'Final')],
    teamNames: DEMO_TEAMS,
    hostName: 'Host',
    recoveryKey: 'DEMO',
    now: T0,
    sample: true,
  })
  for (let i = 0; i < players; i++) {
    const id = `fx-${i}`
    room = run(() => ({ type: 'join', participantId: id, name: DEMO_NAMES[i], demo: true }), { kind: 'participant', id, name: DEMO_NAMES[i] })(room)
  }
  return room
}

export const pipe = (room: Room, ...steps: Step[]) => steps.reduce((r, step) => step(r), room)

export const start = run(() => ({ type: 'event.start' }))
export const arm = run(() => ({ type: 'round.arm' }))
export const practice = run(() => ({ type: 'round.arm', practice: true }))
export const close = run(() => ({ type: 'round.close' }))
export const reopen = run(() => ({ type: 'round.reopen' }))
export const pause = run(() => ({ type: 'event.pause', paused: true }))
export const finish = run(() => ({ type: 'event.finish' }))

export const buzz = (i: number): Step =>
  run((r) => ({ type: 'buzz', participantId: `fx-${i}`, question: r.round.question, attempt: r.round.attempt }), { kind: 'participant', id: `fx-${i}`, name: DEMO_NAMES[i] }, 900 + i * 200)

export const judge = (result: 'correct' | 'incorrect' | 'partial' | 'void'): Step =>
  run((r) => ({ type: 'judge', result, participantId: r.round.buzzes.find((b) => b.state === 'answering')!.participantId, question: r.round.question, attempt: r.round.attempt }))

export const award = (i: number, delta: number): Step => run(() => ({ type: 'score.adjust', contestantId: `fx-${i}`, delta, action: 'bonus', note: '' }))

export const scored = () => pipe(base(), start, award(1, 30), award(2, 20), award(0, 20), award(3, 10))
