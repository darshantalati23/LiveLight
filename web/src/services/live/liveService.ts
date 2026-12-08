/** The real client: REST for getting into a room, a WebSocket once inside. */
import { normaliseCode } from '../../domain/roomCode'
import type { RejectionCode } from '../../domain/types'
import type { CompetitionService, HostedRoom, Outcome, RoomPreview } from '../competitionService'
import type { Secrets } from './protocol'
import { openRoomConnection } from './roomConnection'

/** Never written to storage: closing or reloading the tab forgets them. */
const secrets = new Map<string, Secrets>()
const remember = (code: string, patch: Secrets) => secrets.set(code, { ...secrets.get(code), ...patch })

/** The session cookie is sent by the browser; scripts cannot read it. */
async function request<T>(method: 'GET' | 'POST', path: string, body?: object): Promise<Outcome<{ data: T }>> {
  try {
    const response = await fetch(`/api/v1${path}`, {
      method,
      headers: body && { 'Content-Type': 'application/json' },
      body: body && JSON.stringify(body),
      signal: AbortSignal.timeout(10_000),
    })
    const text = await response.text()
    const data: unknown = text ? JSON.parse(text) : null
    if (response.ok) return { ok: true, data: data as T }
    const error = data as { code?: RejectionCode; detail?: string | null } | null
    return { ok: false, code: error?.code ?? 'SERVICE_UNAVAILABLE', detail: error?.detail ?? undefined }
  } catch {
    // No network, a timeout, or a proxy's HTML error page instead of JSON.
    return { ok: false, code: 'SERVICE_UNAVAILABLE' }
  }
}

export const liveService: CompetitionService = {
  maxCapacity: () => 500,

  async createEvent({ config, stages: [stage] }) {
    const result = await request<{ code: string; recoveryKey: string }>('POST', '/rooms', {
      name: config.name,
      capacity: config.capacity,
      lateJoin: config.lateJoin,
      requireApproval: config.requireApproval,
      passcode: config.passcode,
      leaderboard: config.leaderboard,
      spectators: config.spectators,
      questionSeconds: config.questionSeconds,
      answerSeconds: config.answerSeconds,
      questions: stage.questions,
      scoring: stage.scoring,
    })
    if (!result.ok) return result
    remember(result.data.code, { recoveryKey: result.data.recoveryKey, passcode: config.passcode })
    return { ok: true, code: result.data.code }
  },

  async preview(code) {
    const result = await request<Pick<RoomPreview, 'code' | 'name' | 'needsPasscode' | 'spectators' | 'entriesOpen' | 'finished' | 'joined'>>('GET', `/rooms/${normaliseCode(code)}`)
    return result.ok ? { ok: true, preview: { ...result.data, participation: 'individual', teams: [], selfSelectTeams: false } } : result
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
