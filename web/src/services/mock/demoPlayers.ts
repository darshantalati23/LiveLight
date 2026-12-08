/** Simulated contestants, so one person can rehearse a whole event alone. Demonstration only. */
import { useEffect, useRef, useSyncExternalStore } from 'react'
import { eligibleParticipants } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { useTimerExpiry } from './hooks'
import { mockService } from './mockService'
import { DEMO_NAMES, seeded } from './seed'
import { getFaults, subscribe } from './store'

const TARGET = 12

const as = (id: string, name: string) => ({ kind: 'participant' as const, id, name })

/** Mounted by the host screen in the demonstration. Shows nothing. */
export function HostExtras({ room }: { room: Room }) {
  useDemoPlayers(room)
  useTimerExpiry(room)
  return null
}

function useDemoPlayers(room: Room | null) {
  const faults = useSyncExternalStore(subscribe, getFaults)
  const code = room?.code
  const demoCount = room?.participants.filter((p) => p.demo).length ?? 0
  const filling = !!room && !room.sample && room.phase === 'lobby' && !room.locked && faults.demoJoin
  const latest = useRef(room)
  latest.current = room

  // Arrive one at a time, then report ready.
  useEffect(() => {
    if (!filling || !code) return
    const size = latest.current!.participants.length
    if (demoCount >= Math.min(TARGET, latest.current!.config.capacity - (size - demoCount))) return
    const timer = setTimeout(() => {
      const id = `demo-${code}-${demoCount}`
      const name = DEMO_NAMES[demoCount]
      void mockService
        .send(code, { type: 'join', participantId: id, name, demo: true, passcode: latest.current!.config.passcode }, as(id, name))
        .then((r) => {
          if (r.ok && demoCount % 5 !== 4) void mockService.send(code, { type: 'ready', participantId: id, ready: true }, as(id, name))
        })
    }, 550)
    return () => clearTimeout(timer)
  }, [filling, code, demoCount])

  const roundKey =
    room && !room.paused && (room.phase === 'armed' || room.phase === 'answering')
      ? `${room.code}:${room.round.question}:${room.round.attempt}:${room.round.openedAt}`
      : null

  // Race to the buzzer. Deliberately slow enough for a person to win.
  useEffect(() => {
    const current = latest.current
    if (!roundKey || !current || current.phase !== 'armed' || faults.demoBuzz === 'off') return
    const rand = seeded([...roundKey].reduce((h, c) => Math.imul(h ^ c.charCodeAt(0), 16777619), 2166136261))
    const pool = eligibleParticipants(current)
      .filter((p) => p.demo && p.connection === 'connected')
      .map((p) => ({ p, order: rand() }))
      .sort((a, b) => a.order - b.order)
      .slice(0, 4)
    const base = faults.demoBuzz === 'fast' ? 500 : 3200
    const timers = pool.map(({ p }, i) =>
      setTimeout(
        () => {
          void mockService.send(
            current.code,
            { type: 'buzz', participantId: p.id, question: current.round.question, attempt: current.round.attempt },
            as(p.id, p.name),
          )
        },
        base + i * 420 + rand() * (faults.demoBuzz === 'fast' ? 200 : 1600),
      ),
    )
    return () => timers.forEach(clearTimeout)
  }, [roundKey, faults.demoBuzz])
}
