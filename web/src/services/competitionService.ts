/**
 * What the screens need from whoever owns the competition. Two implementations:
 * services/live talks to the Spring Boot server; services/mock simulates one in
 * this browser for the demonstration. main.tsx binds exactly one at start-up and
 * there is no falling back from one to the other.
 */
import type { ComponentType } from 'react'
import type { Command, EventConfig, RejectionCode, Room, Stage, Team } from '../domain/types'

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
  /** This browser already has a player in the room. */
  joined: boolean
}

export interface HostedRoom {
  code: string
  name: string
  status: 'lobby' | 'live' | 'finished'
  createdAt: number
  players: number
  /** Already saved to someone's account. */
  owned: boolean
}

export interface JoinInput {
  name: string
  passcode: string
  teamId: string | null
}

export type Failure = { ok: false; code: RejectionCode; detail?: string }
export type Outcome<T = object> = ({ ok: true } & T) | Failure

export type LiveRole = 'host' | 'cohost' | 'participant' | 'display' | 'spectator'

/** "recovering" means connected, but the latest state has not arrived yet. */
export type Link = 'online' | 'offline' | 'recovering'

export interface ConnectionState {
  /** The last state the server confirmed. Null until the first one arrives. */
  room: Room | null
  link: Link
  /** The player this connection belongs to. */
  me: string | null
  /** Set when there is no point in retrying. */
  refused: 'UNAUTHORIZED' | 'NOT_FOUND' | 'EXPIRED' | 'SPECTATORS_OFF' | null
  /**
   * The server handling this screen cannot hear the other servers. Everything sent is
   * still decided and saved; changes made through another server may arrive a second late.
   */
  degraded?: boolean
}

export interface RoomConnection {
  getState(): ConnectionState
  subscribe(listener: () => void): () => void
  /** Never rejects: every failure comes back as a code. */
  send(command: Command): Promise<Outcome>
  close(): void
}

export interface CompetitionService {
  maxCapacity(): number
  createEvent(input: CreateEventInput): Promise<Outcome<{ code: string }>>
  preview(code: string): Promise<Outcome<{ preview: RoomPreview }>>
  join(code: string, input: JoinInput): Promise<Outcome>
  recover(code: string, key: string): Promise<Outcome>
  /** `token` is a co-host invitation, which exists only in the demonstration. */
  connect(code: string, role: LiveRole, token?: string): RoomConnection

  /** Live only. */
  hostedRooms?(): Promise<Outcome<{ rooms: HostedRoom[] }>>
  replaceRecoveryKey?(code: string): Promise<Outcome<{ recoveryKey: string }>>

  /** Demonstration only. */
  template?(code: string): Room | null
  HostExtras?: ComponentType<{ room: Room }>
}
