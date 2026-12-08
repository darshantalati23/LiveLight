import { useCallback, useEffect, useState, useSyncExternalStore } from 'react'
import type { Command } from '../domain/types'
import type { CompetitionService, ConnectionState, LiveRole, Outcome, RoomConnection } from './competitionService'

/** Bound once by main.tsx, before anything renders. */
export let service: CompetitionService

export function bindService(implementation: CompetitionService) {
  service = implementation
}

const CONNECTING: ConnectionState = { room: null, link: 'recovering', me: null, refused: null }
const nothing = () => () => {}

/** Opens a live connection for as long as the screen is shown. */
export function useConnection(code: string, role: LiveRole, token?: string) {
  const [connection, setConnection] = useState<RoomConnection | null>(null)
  useEffect(() => {
    const opened = service.connect(code, role, token)
    setConnection(opened)
    return () => {
      setConnection(null)
      opened.close()
    }
  }, [code, role, token])
  const state = useSyncExternalStore(connection?.subscribe ?? nothing, () => connection?.getState() ?? CONNECTING)
  const send = useCallback(
    (command: Command): Promise<Outcome> => connection?.send(command) ?? Promise.resolve({ ok: false, code: 'OFFLINE' }),
    [connection],
  )
  return { ...state, send }
}

export function useNow(active: boolean, interval = 100) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!active) return
    setNow(Date.now())
    const t = setInterval(() => setNow(Date.now()), interval)
    return () => clearInterval(t)
  }, [active, interval])
  return active ? now : Date.now()
}

export function useStored<T>(key: string, initial: T) {
  const [value, setValue] = useState<T>(() => {
    try {
      const raw = localStorage.getItem(`livelight:pref:${key}`)
      return raw === null ? initial : (JSON.parse(raw) as T)
    } catch {
      return initial
    }
  })
  useEffect(() => localStorage.setItem(`livelight:pref:${key}`, JSON.stringify(value)), [key, value])
  return [value, setValue] as const
}
