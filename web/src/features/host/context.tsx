import { createContext, useContext } from 'react'
import type { Actor, Command, Organizer, Permission, Room } from '../../domain/types'
import type { Link } from '../../services/competitionService'

export interface HostContextValue {
  room: Room
  actor: Actor
  isHost: boolean
  /** The co-host at this desk, if it is not the host's. */
  organizer?: Pick<Organizer, 'id' | 'name' | 'role' | 'permissions'>
  can: (permission: Permission) => boolean
  link: Link
  /** See ConnectionState.degraded. */
  degraded?: boolean
  /** A command is on its way and has not been acknowledged. */
  busy: boolean
  send: (command: Command) => Promise<boolean>
}

export const HostContext = createContext<HostContextValue | null>(null)

export function useHost() {
  const value = useContext(HostContext)
  if (!value) throw new Error('useHost outside HostContext')
  return value
}
