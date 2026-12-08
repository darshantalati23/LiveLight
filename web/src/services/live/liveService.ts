/** The real client: REST for getting into a room, a WebSocket once inside. */
import { normaliseCode } from '../../domain/roomCode'
import type { CompetitionService, HostedRoom, RoomPreview } from '../competitionService'
import { request, toSetup } from './api'
import type { Secrets } from './protocol'
import { openRoomConnection } from './roomConnection'

/** Never written to storage: closing or reloading the tab forgets them. */
const secrets = new Map<string, Secrets>()
const remember = (code: string, patch: Secrets) => secrets.set(code, { ...secrets.get(code), ...patch })

export const liveService: CompetitionService = {
  maxCapacity: () => 500,

  async createEvent(input) {
    const result = await request<{ code: string; recoveryKey: string }>('POST', '/rooms', toSetup(input))
    if (!result.ok) return result
    remember(result.data.code, { recoveryKey: result.data.recoveryKey, passcode: input.config.passcode })
    return { ok: true, code: result.data.code }
  },

  async preview(code) {
    const result = await request<Omit<RoomPreview, 'teams'>>('GET', `/rooms/${normaliseCode(code)}`)
    // Team selection follows authenticated join so the server can enforce room policy.
    return result.ok ? { ok: true, preview: { ...result.data, teams: [] } } : result
  },

  join: (code, { name, passcode }) => request('POST', `/rooms/${code}/participants`, { name, passcode }),
  recover: (code, recoveryKey) => request('POST', `/rooms/${normaliseCode(code)}/host-sessions`, { recoveryKey }),

  async replaceRecoveryKey(code) {
    const result = await request<{ recoveryKey: string }>('POST', `/rooms/${code}/recovery-key`)
    if (!result.ok) return result
    remember(code, result.data)
    return { ok: true, ...result.data }
  },

  async hostedRooms() {
    const result = await request<HostedRoom[]>('GET', '/hosted-rooms')
    return result.ok ? { ok: true, rooms: result.data } : result
  },

  connect: (code, role) => openRoomConnection(code, role, () => secrets.get(code) ?? {}),
}
