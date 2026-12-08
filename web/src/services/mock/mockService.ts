import { apply, createRoom } from '../../domain/engine'
import { normaliseCode } from '../../domain/roomCode'
import type { Actor, Command, CommandResult, PlatformConfig, Room } from '../../domain/types'
import type { CreateEventInput, Outcome, RoomPreview } from '../competitionService'
import { buildSeedRooms } from './seed'
import { getFaults, read, setFaults, withLock, write } from './store'

const DEFAULT_PLATFORM: PlatformConfig = {
  maintenance: false,
  maxCapacity: 500,
  retentionDays: 30,
  features: { spectators: true },
}

/** No 0/O or 1/I/L, so codes survive being read aloud or from a projector. */
const ALPHABET = 'ACDEFGHJKMNPQRTUVWXY34679'

const random = (length: number) => {
  const bytes = crypto.getRandomValues(new Uint32Array(length))
  return Array.from(bytes, (b) => ALPHABET[b % ALPHABET.length]).join('')
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

const index = () => read<string[]>('index', [])
const load = (code: string) => read<Room | null>(`room:${code}`, null)

function save(room: Room) {
  write(`room:${room.code}`, room)
  if (!index().includes(room.code)) write('index', [room.code, ...index()])
}

export function seedIfEmpty() {
  if (index().length) return
  buildSeedRooms(Date.now()).forEach(save)
}

/** Everything the simulation can do, including things the real server will not let a browser do. */
interface MockBackend {
  createEvent(input: CreateEventInput): Promise<Outcome<{ code: string }>>
  preview(code: string): Promise<Outcome<{ preview: Omit<RoomPreview, 'joined'> }>>
  recover(code: string, key: string): Promise<{ ok: true } | { ok: false; reason: 'not-found' | 'bad-key' | 'expired' }>
  listEvents(): Room[]
  platform(): PlatformConfig
  setPlatform(patch: Partial<PlatformConfig>): void
  send(code: string, command: Command, actor: Actor): Promise<CommandResult>
  getSnapshot(code: string): Room | null
  /** Best-effort notice that this client is going away. */
  leave(code: string, participantId: string): void
}

export const mockService: MockBackend = {
  async createEvent(input) {
    await sleep(getFaults().latencyMs)
    if (getFaults().serviceDown) return { ok: false, code: 'SERVICE_UNAVAILABLE' }
    const platform = this.platform()
    if (platform.maintenance) return { ok: false, code: 'MAINTENANCE' }
    let code = random(5)
    while (load(code)) code = random(5)
    const recoveryKey = `${random(4)}-${random(4)}-${random(4)}`
    save(
      createRoom({
        ...input,
        config: { ...input.config, capacity: Math.min(input.config.capacity, platform.maxCapacity) },
        code,
        recoveryKey,
        now: Date.now(),
      }),
    )
    return { ok: true, code }
  },

  async preview(rawCode) {
    await sleep(getFaults().latencyMs)
    if (getFaults().serviceDown) return { ok: false, code: 'SERVICE_UNAVAILABLE' }
    const room = load(normaliseCode(rawCode))
    if (!room) return { ok: false, code: 'NOT_FOUND' }
    if (room.status === 'expired') return { ok: false, code: 'EXPIRED' }
    if (room.status === 'suspended') return { ok: false, code: 'SUSPENDED' }
    return {
      ok: true,
      preview: {
        code: room.code,
        name: room.config.name,
        participation: room.config.participation,
        teams: room.teams.map(({ id, name }) => ({ id, name })),
        selfSelectTeams: room.config.selfSelectTeams,
        needsPasscode: !!room.config.passcode,
        spectators: room.config.spectators,
        entriesOpen: !room.locked && (!room.startedAt || room.config.lateJoin),
        finished: room.status === 'finished',
      },
    }
  },

  async recover(rawCode, key) {
    await sleep(getFaults().latencyMs)
    const room = load(normaliseCode(rawCode))
    if (!room) return { ok: false, reason: 'not-found' }
    if (room.status === 'expired') return { ok: false, reason: 'expired' }
    if (room.recoveryKey !== key.trim().toUpperCase()) return { ok: false, reason: 'bad-key' }
    return { ok: true }
  },

  listEvents() {
    return index()
      .map(load)
      .filter((r): r is Room => !!r)
  },

  platform: () => read<PlatformConfig>('platform', DEFAULT_PLATFORM),
  setPlatform(patch) {
    write('platform', { ...this.platform(), ...patch })
  },

  async send(code, command, actor) {
    const faults = getFaults()
    const simulated = actor.id.startsWith('demo-')
    if (faults.serviceDown) {
      await sleep(400)
      return { ok: false, code: 'SERVICE_UNAVAILABLE' }
    }
    if (!simulated && (faults.offline.includes(actor.id) || (actor.kind === 'host' && faults.hostOffline)))
      return { ok: false, code: 'OFFLINE' }
    await sleep(simulated ? 20 : faults.latencyMs)

    return withLock(code, () => {
      let room = load(code)
      if (!room) return { ok: false, code: 'NOT_FOUND' } as const
      if (command.type === 'buzz' && !simulated && getFaults().rejectNextBuzz) {
        setFaults({ rejectNextBuzz: false })
        return { ok: false, code: 'BUZZER_CLOSED' } as const
      }
      if (command.type === 'judge' && actor.kind === 'host' && getFaults().conflictNextJudge) {
        setFaults({ conflictNextJudge: false })
        const other = apply(room, command, { kind: 'host', id: 'cohost-demo', name: 'Meera (co-host)' }, Date.now())
        if (other.ok) {
          save(other.room)
          room = other.room
        }
      }
      const result = apply(room, command, actor, Date.now())
      if (result.ok) save(result.room)
      return result
    })
  },

  getSnapshot: (code) => load(code),

  leave(code, participantId) {
    const room = load(code)
    if (!room) return
    const result = apply(room, { type: 'presence', participantId, connection: 'disconnected' }, { kind: 'system', id: 'sys', name: 'System' }, Date.now())
    if (result.ok) save(result.room)
  },
}
