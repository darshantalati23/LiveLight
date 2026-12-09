import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { RoomConnection } from '../competitionService'
import type { WireView } from './protocol'
import { openRoomConnection } from './roomConnection'

/** A socket the test plays the server for. */
class FakeSocket {
  static all: FakeSocket[] = []
  static get last() {
    return FakeSocket.all.at(-1)!
  }
  sent: { id: string; type: string; attemptId?: string; payload: Record<string, unknown> }[] = []
  onopen?: () => void
  onmessage?: (e: { data: string }) => void
  onclose?: (e: { code: number }) => void
  constructor(readonly url: string) {
    FakeSocket.all.push(this)
  }
  send(text: string) {
    this.sent.push(JSON.parse(text))
  }
  close() {}
  receive(message: object) {
    this.onmessage?.({ data: JSON.stringify(message) })
  }
  snapshot(version: number, phase = 'armed', extra: Partial<WireView['game']> = {}) {
    this.receive({ kind: 'event', type: 'room.snapshot', version, serverTime: Date.now() + 5000, payload: view(phase, extra) })
  }
  ack(index: number, roomVersion: number, code: string | null = null) {
    this.receive({ kind: 'ack', commandId: this.sent[index].id, status: code ? 'rejected' : 'accepted', code, detail: null, roomVersion, serverTime: Date.now() })
  }
}

const view = (phase: string, extra: Partial<WireView['game']>) => ({
  me: { id: 'me', name: 'Asha', status: 'active', ready: false },
  buzzes: 0,
  game: {
    code: 'QK7TD', name: 'Quiz', status: 'open', phase, paused: false, locked: false, hostAway: false, leaderboard: 'live', stageName: 'Main round', questions: 10,
    round: { id: 'attempt-1', question: 1, attempt: 1, practice: false, outcome: null, openedAt: 1, excluded: [], buzz: null },
    timer: null, display: { scene: 'auto', announcement: '', hideScores: false }, standings: [], createdAt: 0, startedAt: 1, finishedAt: null, ...extra,
  },
})

const BUZZ = { type: 'buzz', roundId: 'attempt-1', participantId: 'me', question: 1, attempt: 1 } as const
let connection: RoomConnection
const listen: Record<string, () => void> = {}

beforeEach(() => {
  vi.useFakeTimers()
  FakeSocket.all = []
  const target = { addEventListener: (name: string, fn: () => void) => (listen[name] = fn), removeEventListener() {} }
  vi.stubGlobal('WebSocket', FakeSocket)
  vi.stubGlobal('location', { protocol: 'https:', host: 'quiz.test' })
  vi.stubGlobal('window', target)
  vi.stubGlobal('document', { ...target, visibilityState: 'visible' })
  connection = openRoomConnection('QK7TD', 'participant', () => ({}))
})
afterEach(() => {
  connection.close()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

const goOnline = (version = 1) => {
  FakeSocket.last.onopen?.()
  FakeSocket.last.snapshot(version)
}

describe('link', () => {
  it('unlocks only after the first snapshot, not when the socket opens', async () => {
    FakeSocket.last.onopen?.()
    expect(connection.getState().link).toBe('recovering')
    expect(await connection.send(BUZZ)).toEqual({ ok: false, code: 'OFFLINE' })
    FakeSocket.last.snapshot(1)
    expect(connection.getState()).toMatchObject({ link: 'online', me: 'me', room: { phase: 'armed' } })
  })

  it('keeps the last room while offline, then reconnects and applies the new state', () => {
    goOnline(9)
    FakeSocket.last.onclose?.({ code: 1006 })
    expect(connection.getState()).toMatchObject({ link: 'offline', room: { phase: 'armed' } })
    vi.advanceTimersByTime(500)
    expect(FakeSocket.all).toHaveLength(2)
    // Lower version than before, yet applied: it is the first on this connection.
    FakeSocket.last.snapshot(3, 'ready')
    expect(connection.getState()).toMatchObject({ link: 'online', room: { phase: 'ready' } })
  })

  it('ignores an older snapshot on the same connection', () => {
    goOnline(5)
    FakeSocket.last.snapshot(4, 'ready')
    expect(connection.getState().room?.phase).toBe('armed')
  })

  it('says when its server cannot hear the others, and when it can again', () => {
    goOnline(5)
    FakeSocket.last.receive({ kind: 'event', type: 'room.snapshot', version: 5, serverTime: Date.now(), payload: view('armed', {}), degraded: true })
    expect(connection.getState()).toMatchObject({ link: 'online', degraded: true })
    FakeSocket.last.snapshot(6)
    expect(connection.getState().degraded).toBe(false)
  })

  it('reconnecting to another server shows its full state, whatever came before', () => {
    goOnline(7)
    FakeSocket.last.onclose?.({ code: 1006 })
    vi.advanceTimersByTime(500)
    // Another replica answers with the same version: the first snapshot of a connection always counts.
    FakeSocket.last.snapshot(7, 'answering')
    expect(connection.getState()).toMatchObject({ link: 'online', room: { phase: 'answering' } })
  })

  it('stops for good when the server refuses', () => {
    FakeSocket.last.onclose?.({ code: 4401 })
    vi.advanceTimersByTime(60_000)
    expect(connection.getState().refused).toBe('UNAUTHORIZED')
    expect(FakeSocket.all).toHaveLength(1)
  })

  it('notices a silent link, and an offline event at once', () => {
    goOnline()
    vi.advanceTimersByTime(28_000)
    expect(connection.getState().link).not.toBe('online')
    goOnline()
    listen.offline()
    expect(connection.getState().link).toBe('offline')
  })

  it('shows deadlines in this device’s own time', () => {
    const now = Date.now()
    FakeSocket.last.snapshot(1, 'armed', { timer: { kind: 'question', totalMs: 10_000, remainingMs: 10_000, endsAt: now + 15_000 } })
    expect(connection.getState().room?.timer?.endsAt).toBe(now + 10_000)
  })
})

describe('commands', () => {
  it('recovers a failed send without replaying the buzz', async () => {
    goOnline()
    vi.spyOn(FakeSocket.last, 'send').mockImplementationOnce(() => { throw new Error('Disconnected') })
    expect(await connection.send(BUZZ)).toEqual({ ok: false, code: 'UNCONFIRMED' })
    expect(connection.getState().link).toBe('offline')
    vi.advanceTimersByTime(500)
    goOnline()
    expect(FakeSocket.last.sent).toHaveLength(0)
  })
  it('answers only once this screen has the change', async () => {
    goOnline(1)
    const done = vi.fn()
    void connection.send(BUZZ).then(done)
    FakeSocket.last.ack(0, 2)
    await vi.advanceTimersByTimeAsync(100)
    expect(done).not.toHaveBeenCalled()
    FakeSocket.last.snapshot(2, 'answering')
    await vi.advanceTimersByTimeAsync(0)
    expect(done).toHaveBeenCalledWith({ ok: true })
  })

  it('passes on a rejection', async () => {
    goOnline(1)
    const result = connection.send(BUZZ)
    FakeSocket.last.ack(0, 1, 'BEATEN')
    expect(await result).toMatchObject({ ok: false, code: 'BEATEN' })
  })

  it('never resends a buzz', async () => {
    goOnline()
    const result = connection.send(BUZZ)
    FakeSocket.last.onclose?.({ code: 1006 })
    expect(await result).toMatchObject({ ok: false, code: 'UNCONFIRMED' })
    vi.advanceTimersByTime(500)
    goOnline(2)
    expect(FakeSocket.last.sent).toEqual([])
  })

  it('resends a host command once, with the same id', async () => {
    goOnline()
    const result = connection.send({ type: 'event.start' })
    const { id } = FakeSocket.last.sent[0]
    FakeSocket.last.onclose?.({ code: 1006 })
    vi.advanceTimersByTime(500)
    goOnline(2)
    expect(FakeSocket.last.sent.map((c) => c.id)).toEqual([id])
    FakeSocket.last.ack(0, 2)
    expect(await result).toEqual({ ok: true })
  })

  it('gives up honestly when the link does not come back', async () => {
    goOnline()
    const result = connection.send({ type: 'event.start' })
    FakeSocket.last.onclose?.({ code: 1006 })
    await vi.advanceTimersByTimeAsync(10_000)
    expect(await result).toMatchObject({ ok: false, code: 'UNCONFIRMED' })
  })

  it('treats a missing answer as a dead link', async () => {
    goOnline()
    const result = connection.send(BUZZ)
    await vi.advanceTimersByTimeAsync(8_000)
    expect(await result).toMatchObject({ ok: false, code: 'UNCONFIRMED' })
  })

  it('refuses commands only the demonstration has', async () => {
    goOnline()
    expect(await connection.send({ type: 'config.update', patch: { lateJoin: true } })).toMatchObject({ ok: false })
    expect(FakeSocket.last.sent).toEqual([])
  })
})
