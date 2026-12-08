/**
 * The backend boundary. UI code depends on this interface only; the prototype
 * binds it to services/mock. A Spring Boot client implements the same shape with
 * REST for the first group and a WebSocket for the second.
 */
import type {
  Actor,
  Command,
  CommandResult,
  EventConfig,
  PlatformConfig,
  RejectionCode,
  Room,
  Stage,
  Team,
} from '../domain/types'

export interface CreateEventInput {
  config: EventConfig
  stages: Stage[]
  teamNames: string[]
  hostName: string
}

export interface RoomPreview {
  code: string
  name: string
  participation: EventConfig['participation']
  teams: Pick<Team, 'id' | 'name'>[]
  selfSelectTeams: boolean
  needsPasscode: boolean
  spectators: boolean
  entriesOpen: boolean
  finished: boolean
}

export type Outcome<T> = ({ ok: true } & T) | { ok: false; code: RejectionCode }

export interface CompetitionService {
  // Request / response (REST)
  createEvent(input: CreateEventInput): Promise<Outcome<{ code: string; recoveryKey: string }>>
  preview(code: string): Promise<Outcome<{ preview: RoomPreview }>>
  recover(code: string, key: string): Promise<{ ok: true } | { ok: false; reason: 'not-found' | 'bad-key' | 'expired' }>
  listEvents(): Room[]
  platform(): PlatformConfig
  setPlatform(patch: Partial<PlatformConfig>): void

  // Live room (WebSocket)
  send(code: string, command: Command, actor: Actor): Promise<CommandResult>
  getSnapshot(code: string): Room | null
  subscribe(listener: () => void): () => void
  /** Best-effort notice that this client is going away. */
  leave(code: string, participantId: string): void
}
