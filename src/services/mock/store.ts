/**
 * LOCAL SIMULATION ONLY. localStorage stands in for the server database,
 * the Web Locks API serialises commands, and BroadcastChannel tells other tabs
 * of this browser to re-read. Nothing here crosses devices.
 */
const PREFIX = 'livelight:v1:'

const listeners = new Set<() => void>()
const channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel('livelight')
const emit = () => listeners.forEach((l) => l())

channel?.addEventListener('message', emit)
window.addEventListener('storage', (e) => {
  if (e.key === null || e.key.startsWith(PREFIX)) emit()
})

const cache = new Map<string, { raw: string | null; value: unknown }>()

/** Returns the same object until the stored string changes. */
export function read<T>(key: string, fallback: T): T {
  const raw = localStorage.getItem(PREFIX + key)
  const hit = cache.get(key)
  if (hit && hit.raw === raw) return hit.value as T
  let value: T = fallback
  if (raw !== null) {
    try {
      value = JSON.parse(raw) as T
    } catch {
      value = fallback
    }
  }
  cache.set(key, { raw, value })
  return value
}

export function write(key: string, value: unknown) {
  localStorage.setItem(PREFIX + key, JSON.stringify(value))
  emit()
  channel?.postMessage(key)
}

export function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

export function clearAll() {
  Object.keys(localStorage)
    .filter((k) => k.startsWith(PREFIX))
    .forEach((k) => localStorage.removeItem(k))
  cache.clear()
  emit()
  channel?.postMessage('*')
}

export function withLock<T>(name: string, fn: () => T): Promise<T> {
  // navigator.locks needs a secure context; plain-HTTP LAN testing falls back.
  if (!navigator.locks) return Promise.resolve(fn())
  return navigator.locks.request(PREFIX + name, async () => fn()) as Promise<T>
}

/** Failure injection, driven by the development-only scenario page. */
export interface Faults {
  latencyMs: number
  offline: string[]
  hostOffline: boolean
  serviceDown: boolean
  rejectNextBuzz: boolean
  conflictNextJudge: boolean
  historyUnavailable: boolean
  demoJoin: boolean
  demoBuzz: 'off' | 'normal' | 'fast'
}

export const DEFAULT_FAULTS: Faults = {
  latencyMs: 220,
  offline: [],
  hostOffline: false,
  serviceDown: false,
  rejectNextBuzz: false,
  conflictNextJudge: false,
  historyUnavailable: false,
  demoJoin: true,
  demoBuzz: 'normal',
}

export const getFaults = () => read<Faults>('faults', DEFAULT_FAULTS)
export const setFaults = (patch: Partial<Faults>) => write('faults', { ...getFaults(), ...patch })
