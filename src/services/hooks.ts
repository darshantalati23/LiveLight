import { useEffect, useRef, useState, useSyncExternalStore } from 'react'
import type { Room } from '../domain/types'
import { mockService } from './mock/mockService'
import { getFaults, subscribe } from './mock/store'

/** Swap this binding for the real client when the backend exists. */
export const service = mockService

export function useRoomSnapshot(code: string): Room | null {
  return useSyncExternalStore(subscribe, () => service.getSnapshot(code))
}

export function useEvents(): Room[] {
  const version = useSyncExternalStore(subscribe, () =>
    service
      .listEvents()
      .map((r) => `${r.code}:${r.seq}:${r.status}:${r.participants.map((p) => `${p.connection[0]}${p.status[0]}`).join('')}`)
      .join(),
  )
  const [events, setEvents] = useState(() => service.listEvents())
  useEffect(() => setEvents(service.listEvents()), [version])
  return events
}

export type Link = 'online' | 'offline' | 'recovering'

const subscribeNetwork = (cb: () => void) => {
  window.addEventListener('online', cb)
  window.addEventListener('offline', cb)
  const unsubscribe = subscribe(cb)
  return () => {
    window.removeEventListener('online', cb)
    window.removeEventListener('offline', cb)
    unsubscribe()
  }
}

/** This client's link to the authority, including the recovery step. */
export function useLink(clientId: string, role: 'host' | 'other' = 'other'): Link {
  const down = useSyncExternalStore(subscribeNetwork, () => {
    const f = getFaults()
    return !navigator.onLine || f.serviceDown || f.offline.includes(clientId) || (role === 'host' && f.hostOffline)
  })
  const [recovering, setRecovering] = useState(false)
  const was = useRef(down)
  useEffect(() => {
    if (was.current && !down) {
      setRecovering(true)
      const t = setTimeout(() => setRecovering(false), 1400)
      was.current = down
      return () => clearTimeout(t)
    }
    was.current = down
  }, [down])
  if (down) return 'offline'
  return recovering || was.current ? 'recovering' : 'online'
}

/** Live snapshot that freezes at the last known state while the link is down. */
export function useRoom(code: string, clientId: string, role: 'host' | 'other' = 'other') {
  const live = useRoomSnapshot(code)
  const link = useLink(clientId, role)
  const held = useRef(live)
  if (link === 'online' || !held.current || held.current.code !== code) held.current = live
  return { room: link === 'online' ? live : held.current, link }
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

/** The server owns expiry in production; here the host screen reports it. */
export function useTimerExpiry(room: Room | null) {
  const endsAt = room?.timer?.endsAt
  const code = room?.code
  useEffect(() => {
    if (!endsAt || !code) return
    const t = setTimeout(
      () => void service.send(code, { type: 'timer.expire', endsAt }, { kind: 'system', id: 'sys', name: 'System' }),
      Math.max(0, endsAt - Date.now()),
    )
    return () => clearTimeout(t)
  }, [endsAt, code])
}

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
