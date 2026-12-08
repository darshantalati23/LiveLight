/**
 * Demonstration rooms. Finished events are produced by replaying scripted
 * commands through the engine, so reports and replay read consistent history.
 */
import { apply, createRoom, DEFAULT_CONFIG, makeStage } from '../../domain/engine'
import { eligibleParticipants } from '../../domain/selectors'
import type { Actor, Command, EventConfig, Room } from '../../domain/types'

export const DEMO_NAMES = [
  'Ishaan R.', 'Meera K.', 'Tanvi', 'Joel D.', 'Farah S.', 'Kabir', 'Nisha P.', 'Dev M.',
  'Ananya', 'Rohit B.', 'Sana', 'Vikram J.', 'Pooja T.', 'Arjun', 'Leena', 'Imran Q.',
]
export const DEMO_TEAMS = ['Kites', 'Monsoon', 'Compass', 'Anvil']

/** Small deterministic PRNG so every load shows the same sample history. */
export function seeded(seed: number) {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const HOST: Actor = { kind: 'host', id: 'host', name: 'Host' }

class Script {
  room: Room
  now: number
  constructor(room: Room, now: number) {
    this.room = room
    this.now = now
  }
  run(command: Command, actor: Actor = HOST, wait = 4000) {
    this.now += wait
    const result = apply(this.room, command, actor, this.now)
    if (result.ok) this.room = result.room
    return result.ok
  }
  join(id: string, name: string, teamId?: string) {
    this.run({ type: 'join', participantId: id, name, teamId, demo: true, passcode: this.room.config.passcode }, { kind: 'participant', id, name }, 900)
  }
}

function lobby(code: string, over: Partial<EventConfig>, players: number, now: number) {
  const config: EventConfig = { ...DEFAULT_CONFIG, ...over }
  const script = new Script(
    createRoom({
      code,
      config,
      stages: [makeStage('st1', 'Main round')],
      teamNames: DEMO_TEAMS,
      hostName: 'Demo host',
      recoveryKey: `DEMO-${code}`,
      now,
      sample: true,
    }),
    now,
  )
  for (let i = 0; i < players; i++) script.join(`demo-${code}-${i}`, DEMO_NAMES[i], DEMO_TEAMS[i % 4] && `t${(i % 4) + 1}`)
  return script
}

interface HistorySpec {
  code: string
  name: string
  participation: EventConfig['participation']
  players: number
  stages: { name: string; questions: number; mode: 'classic' | 'rebound' | 'ranked'; advance?: number }[]
  seed: number
  daysAgo: number
}

function history(spec: HistorySpec, now: number): Room {
  const start = now - spec.daysAgo * 86_400_000
  const rand = seeded(spec.seed)
  const s = lobby(spec.code, { name: spec.name, participation: spec.participation }, 0, start)
  s.room.stages = spec.stages.map((st, i) =>
    makeStage(`st${i + 1}`, st.name, { questions: st.questions, mode: st.mode, advance: st.advance ?? 0 }),
  )
  s.room.activeStageId = 'st1'
  for (let i = 0; i < spec.players; i++) s.join(`demo-${spec.code}-${i}`, DEMO_NAMES[i], `t${(i % 4) + 1}`)
  s.run({ type: 'event.start' })

  spec.stages.forEach((stage, stageIndex) => {
    if (stageIndex > 0) s.run({ type: 'stage.complete', qualifiers: null }, HOST, 90_000)
    for (let q = 0; q < stage.questions; q++) {
      s.run({ type: 'round.arm' }, HOST, 20_000)
      for (let attempt = 0; attempt < 2; attempt++) {
        const pool = eligibleParticipants(s.room)
        if (!pool.length) break
        const player = pool[Math.floor(rand() * pool.length)]
        s.run(
          { type: 'buzz', participantId: player.id, question: s.room.round.question, attempt: s.room.round.attempt },
          { kind: 'participant', id: player.id, name: player.name },
          600 + Math.floor(rand() * 2400),
        )
        const roll = rand()
        const result = roll < 0.62 ? 'correct' : roll < 0.72 ? 'partial' : 'incorrect'
        s.run(
          { type: 'judge', result, participantId: player.id, question: s.room.round.question, attempt: s.room.round.attempt },
          HOST,
          8000,
        )
        if (result !== 'incorrect' || rand() < 0.4 || stage.mode === 'ranked') break
        s.run({ type: 'round.reopen' })
      }
      if (q === 3 && stageIndex === 0) {
        const p = s.room.participants[2]
        s.run({ type: 'presence', participantId: p.id, connection: 'disconnected' }, { kind: 'system', id: 'sys', name: 'System' })
        s.run({ type: 'presence', participantId: p.id, connection: 'connected' }, { kind: 'system', id: 'sys', name: 'System' }, 14_000)
      }
      if (q === 5 && stageIndex === 0) {
        s.run({ type: 'score.undo' })
        const target = spec.participation === 'team' ? 't2' : s.room.participants[1].id
        s.run({ type: 'score.adjust', contestantId: target, delta: 5, action: 'correction', note: 'Answer accepted after review' })
      }
      s.run({ type: 'round.next' })
    }
  })
  s.run({ type: 'event.finish' }, HOST, 30_000)
  return s.room
}

export function buildSeedRooms(now: number): Room[] {
  const quest = lobby('QUEST', { name: 'Friday Quiz (demo)', participation: 'team' }, 12, now)
  const pass = lobby('PASS7', { name: 'Private demo room', passcode: 'tiger' }, 5, now)
  const full = lobby('FULL7', { name: 'Full demo room', capacity: 3 }, 3, now)
  const shut = lobby('SHUT7', { name: 'Closed-entry demo room' }, 4, now)
  shut.run({ type: 'entries.lock', locked: true })
  const past = lobby('PAST7', { name: 'Expired demo room' }, 0, now - 90 * 86_400_000)
  past.room.status = 'expired'

  const past1 = history(
    {
      code: 'KT9MX',
      name: 'Department Quiz Night (sample)',
      participation: 'team',
      players: 12,
      stages: [
        { name: 'Qualifier', questions: 10, mode: 'rebound', advance: 3 },
        { name: 'Final', questions: 8, mode: 'classic' },
      ],
      seed: 41,
      daysAgo: 6,
    },
    now,
  )
  const past2 = history(
    {
      code: 'R4WCE',
      name: 'Orientation Buzzer Round (sample)',
      participation: 'individual',
      players: 10,
      stages: [{ name: 'Main round', questions: 12, mode: 'classic' }],
      seed: 7,
      daysAgo: 23,
    },
    now,
  )

  return [quest.room, pass.room, full.room, shut.room, past.room, past1, past2]
}
