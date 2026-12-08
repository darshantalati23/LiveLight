/** For the pages that exist only in the demonstration and read the simulation directly. */
import { useEffect, useState, useSyncExternalStore } from 'react'
import type { Room } from '../../domain/types'
import { mockService } from './mockService'
import { subscribe } from './store'

export function useRoomSnapshot(code: string): Room | null {
  return useSyncExternalStore(subscribe, () => mockService.getSnapshot(code))
}

export function useEvents(): Room[] {
  const version = useSyncExternalStore(subscribe, () =>
    mockService
      .listEvents()
      .map((r) => `${r.code}:${r.seq}:${r.status}:${r.participants.map((p) => `${p.connection[0]}${p.status[0]}`).join('')}`)
      .join(),
  )
  const [events, setEvents] = useState(() => mockService.listEvents())
  useEffect(() => setEvents(mockService.listEvents()), [version])
  return events
}

/** The real server owns expiry; here the host screen reports it. */
export function useTimerExpiry(room: Room) {
  const { code, timer } = room
  const endsAt = timer?.endsAt
  useEffect(() => {
    if (!endsAt) return
    const t = setTimeout(
      () => void mockService.send(code, { type: 'timer.expire', endsAt }, { kind: 'system', id: 'sys', name: 'System' }),
      Math.max(0, endsAt - Date.now()),
    )
    return () => clearTimeout(t)
  }, [endsAt, code])
}
