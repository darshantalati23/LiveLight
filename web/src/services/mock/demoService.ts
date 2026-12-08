/** Fits the in-browser simulation to the same interface as the real server. */
import { normaliseCode } from '../../domain/roomCode'
import { participantById } from '../../domain/selectors'
import type { Actor, Room } from '../../domain/types'
import type { CompetitionService, ConnectionState, LiveRole, RoomConnection } from '../competitionService'
import { HostExtras } from './demoPlayers'
import { mockService, seedIfEmpty } from './mockService'
import { getFaults, subscribe } from './store'

/** A per-tab identity, so two tabs can be two different players. */
export function tabId(scope: string): string {
  const key = `livelight:id:${scope}`
  let id = sessionStorage.getItem(key)
  if (!id) {
    id = `p-${crypto.getRandomValues(new Uint32Array(2)).join('-')}`
    sessionStorage.setItem(key, id)
  }
  return id
}

function refusal(room: Room | null, role: LiveRole): ConnectionState['refused'] {
  if (!room) return 'NOT_FOUND'
  if (room.status === 'expired') return 'EXPIRED'
  if (role === 'participant' && !participantById(room, tabId(room.code))) return 'UNAUTHORIZED'
  if (role === 'spectator' && (!room.config.spectators || !mockService.platform().features.spectators)) return 'SPECTATORS_OFF'
  return null
}

function connect(code: string, role: LiveRole, token?: string): RoomConnection {
  const me = role === 'participant' ? tabId(code) : null
  const listeners = new Set<() => void>()
  let recovery: ReturnType<typeof setTimeout> | undefined

  const actor = (): Actor => {
    const room = mockService.getSnapshot(code)
    if (me) return { kind: 'participant', id: me, name: (room && participantById(room, me)?.name) ?? 'Player' }
    const organizer = token ? room?.organizers.find((o) => o.token === token) : undefined
    if (organizer) return { kind: 'moderator', id: organizer.id, name: organizer.name }
    return { kind: 'host', id: 'host', name: 'Host' }
  }
  const isDown = () => {
    const f = getFaults()
    return !navigator.onLine || f.serviceDown || f.offline.includes(me ?? (role === 'host' ? actor().id : role)) || (role === 'host' && f.hostOffline)
  }
  const arrive = () => {
    if (me && !state.refused) void mockService.send(code, { type: 'presence', participantId: me, connection: 'connected' }, actor())
  }

  const initial = mockService.getSnapshot(code)
  let state: ConnectionState = { room: initial, link: isDown() ? 'offline' : 'online', me, refused: refusal(initial, role) }
  const set = (patch: Partial<ConnectionState>) => {
    const next = { ...state, ...patch }
    if (next.room === state.room && next.link === state.link && next.refused === state.refused) return
    state = next
    listeners.forEach((l) => l())
  }
  /** While the link is down the screen keeps the last state it had. */
  const refresh = () => {
    if (isDown()) {
      clearTimeout(recovery)
      set({ link: 'offline' })
    } else if (state.link === 'offline') {
      set({ link: 'recovering' })
      recovery = setTimeout(() => {
        set({ link: 'online' })
        refresh()
        arrive()
      }, 1400)
    } else if (state.link === 'online') {
      const room = mockService.getSnapshot(code)
      set({ room, refused: refusal(room, role) })
    }
  }
  const leave = () => me && mockService.leave(code, me)

  const unsubscribe = subscribe(refresh)
  window.addEventListener('online', refresh)
  window.addEventListener('offline', refresh)
  window.addEventListener('pagehide', leave)
  arrive()

  return {
    getState: () => state,
    subscribe(listener) {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    async send(command) {
      if (state.link !== 'online') return { ok: false, code: 'OFFLINE' }
      const result = await mockService.send(code, command, actor())
      return result.ok ? { ok: true } : result
    },
    close() {
      clearTimeout(recovery)
      unsubscribe()
      window.removeEventListener('online', refresh)
      window.removeEventListener('offline', refresh)
      window.removeEventListener('pagehide', leave)
      listeners.clear()
    },
  }
}

seedIfEmpty()

export const demoService: CompetitionService = {
  maxCapacity: () => mockService.platform().maxCapacity,
  createEvent: (input) => mockService.createEvent(input),

  async preview(code) {
    const result = await mockService.preview(code)
    if (!result.ok) return result
    const room = mockService.getSnapshot(result.preview.code)
    const mine = room && participantById(room, tabId(room.code))
    return { ok: true, preview: { ...result.preview, joined: !!mine && mine.status !== 'removed' } }
  },

  async join(code, { name, passcode, teamId }) {
    const id = tabId(code)
    const result = await mockService.send(code, { type: 'join', participantId: id, name, passcode, teamId }, { kind: 'participant', id, name })
    return result.ok ? { ok: true } : result
  },

  async recover(code, key) {
    const result = await mockService.recover(code, key)
    if (result.ok) return result
    return { ok: false, code: ({ 'not-found': 'NOT_FOUND', 'bad-key': 'BAD_RECOVERY_KEY', expired: 'EXPIRED' } as const)[result.reason] }
  },

  connect,
  template: (code) => mockService.getSnapshot(normaliseCode(code)),
  HostExtras,
}
