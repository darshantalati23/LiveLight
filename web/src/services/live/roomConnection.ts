/**
 * One WebSocket to one room, kept alive. The rules it follows are listed under
 * "Client rules" in docs/ws-protocol.md.
 */
import type { ConnectionState, LiveRole, Outcome, RoomConnection } from '../competitionService'
import { toRoom, toWire } from './protocol'
import type { Secrets, ServerMessage, WireCommand } from './protocol'

const ACK_TIMEOUT = 8_000
/** The server sends something at least every 10 s. */
const SILENCE_LIMIT = 25_000
const RESEND_WINDOW = 10_000
const REFUSALS: Record<number, ConnectionState['refused']> = { 4401: 'UNAUTHORIZED', 4403: 'SPECTATORS_OFF', 4404: 'NOT_FOUND' }

interface Pending {
  command: WireCommand
  resolve: (result: Outcome) => void
  timer?: ReturnType<typeof setTimeout>
  resent: boolean
}

/** crypto.randomUUID needs HTTPS, and phones on a local network may be on plain HTTP. */
function uuid() {
  const b = crypto.getRandomValues(new Uint8Array(16))
  b[6] = (b[6] & 0x0f) | 0x40
  b[8] = (b[8] & 0x3f) | 0x80
  const hex = Array.from(b, (n) => n.toString(16).padStart(2, '0')).join('')
  return hex.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5')
}

export function openRoomConnection(code: string, role: LiveRole, secrets: () => Secrets): RoomConnection {
  let state: ConnectionState = { room: null, link: 'recovering', me: null, refused: null }
  let version = -1
  let clockOffset = -Infinity
  let socket: WebSocket | null = null
  let lastHeard = 0
  let failures = 0
  let retry: ReturnType<typeof setTimeout> | undefined
  let closed = false
  const listeners = new Set<() => void>()
  const pending = new Map<string, Pending>()

  const update = (patch: Partial<ConnectionState>) => {
    state = { ...state, ...patch }
    listeners.forEach((l) => l())
  }

  // ---- Link ----

  function open() {
    clearTimeout(retry)
    if (closed || socket || state.refused) return
    lastHeard = Date.now()
    clockOffset = -Infinity
    const opened = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/api/v1/rooms/${code}/live?role=${role}`)
    socket = opened
    // Connected is not synchronised: controls stay locked until a snapshot arrives.
    opened.onopen = () => socket === opened && update({ link: 'recovering' })
    opened.onmessage = (e) => socket === opened && receive(JSON.parse(e.data as string) as ServerMessage)
    opened.onclose = (e) => {
      if (socket !== opened) return
      const refused = REFUSALS[e.code] ?? null
      if (refused) update({ refused })
      drop()
    }
  }

  /** Gives up on the current socket, whether or not it knows it is dead. */
  function drop() {
    const old = socket
    socket = null
    old?.close()
    if (state.link !== 'offline') update({ link: 'offline' })
    for (const [id, p] of pending) {
      clearTimeout(p.timer)
      // A late buzz would be unfair, so it is never resent. Other commands get one
      // more try with the same id, which the server will not apply twice.
      if (closed || state.refused || p.resent || p.command.type === 'buzz') giveUp(id)
      else p.timer = setTimeout(() => giveUp(id), RESEND_WINDOW)
    }
    if (closed || state.refused) return
    // Jitter, so a whole hall does not reconnect in the same instant.
    const delay = Math.min(10_000, 500 * 2 ** failures++) * (0.5 + Math.random() / 2)
    clearTimeout(retry)
    retry = setTimeout(open, delay)
  }

  function receive(message: ServerMessage) {
    lastHeard = Date.now()
    if (message.kind === 'ack') {
      const p = pending.get(message.commandId)
      if (!p) return
      clearTimeout(p.timer)
      pending.delete(message.commandId)
      const accepted = message.status === 'accepted'
      const result: Outcome = accepted ? { ok: true } : { ok: false, code: message.code ?? 'SERVER_ERROR', detail: message.detail ?? undefined }
      void reached(message.roomVersion).then(() => p.resolve(result))
      return
    }
    if (message.kind === 'error') return
    // The quickest message gives the best estimate; slower ones only add delay.
    clockOffset = Math.max(clockOffset, message.serverTime - Date.now())
    if (message.kind !== 'event') return
    const first = state.link !== 'online'
    if (!first && message.version < version) return
    version = message.version
    failures = 0
    update({ room: toRoom(message.payload, secrets(), clockOffset), me: message.payload.me?.id ?? null, link: 'online', degraded: message.degraded === true })
    if (first) {
      for (const [id, p] of pending) {
        p.resent = true
        transmit(id, p)
      }
    }
  }

  // ---- Commands ----

  function transmit(id: string, p: Pending) {
    clearTimeout(p.timer)
    p.timer = setTimeout(drop, ACK_TIMEOUT)
    try {
      socket?.send(JSON.stringify({ v: 1, id, room: code, ...p.command }))
    } catch {
      // The socket can close between the online snapshot and this send.
      drop()
    }
  }

  /** Nobody knows whether the server got it. The next snapshot will show. */
  function giveUp(id: string) {
    const p = pending.get(id)
    clearTimeout(p?.timer)
    pending.delete(id)
    p?.resolve({ ok: false, code: 'UNCONFIRMED' })
  }

  /** Waits until this screen shows the change, so a button is not re-enabled over old state. */
  function reached(target: number) {
    return new Promise<void>((resolve) => {
      if (version >= target) return resolve()
      const done = () => {
        clearTimeout(limit)
        listeners.delete(check)
        resolve()
      }
      const check = () => version >= target && done()
      const limit = setTimeout(done, 2_000)
      listeners.add(check)
    })
  }

  // ---- Wake-ups ----

  const onOffline = () => drop()
  const onWake = () => {
    if (document.visibilityState === 'hidden') return
    // A phone that slept may hold a dead socket that still claims to be open.
    if (socket && Date.now() - lastHeard > 12_000) drop()
    if (!socket) open()
  }
  const watchdog = setInterval(() => {
    if (socket && Date.now() - lastHeard > (state.link === 'online' ? SILENCE_LIMIT : ACK_TIMEOUT)) drop()
  }, 2_000)
  window.addEventListener('offline', onOffline)
  window.addEventListener('online', onWake)
  document.addEventListener('visibilitychange', onWake)
  open()

  return {
    getState: () => state,
    subscribe(listener) {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    send(command) {
      const wire = toWire(command)
      if (!wire) return Promise.resolve({ ok: false, code: 'NOT_ALLOWED_NOW' })
      if (state.link !== 'online') return Promise.resolve({ ok: false, code: 'OFFLINE' })
      return new Promise((resolve) => {
        const id = uuid()
        const p: Pending = { command: wire, resolve, resent: false }
        pending.set(id, p)
        transmit(id, p)
      })
    },
    close() {
      closed = true
      clearInterval(watchdog)
      clearTimeout(retry)
      window.removeEventListener('offline', onOffline)
      window.removeEventListener('online', onWake)
      document.removeEventListener('visibilitychange', onWake)
      listeners.clear()
      drop()
    },
  }
}
