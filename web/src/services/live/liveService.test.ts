import { afterEach, expect, it, vi } from 'vitest'
import { liveService } from './liveService'

const answerWith = (fetch: () => Promise<unknown>) => vi.stubGlobal('fetch', vi.fn(fetch))
afterEach(() => vi.unstubAllGlobals())

const join = () => liveService.join('QK7TD', { name: 'Asha', passcode: '', teamId: null })

it('reports a failed request instead of throwing, and never simulates a room', async () => {
  answerWith(() => Promise.reject(new TypeError('Failed to fetch')))
  expect(await join()).toEqual({ ok: false, code: 'SERVICE_UNAVAILABLE' })
})

it('copes with an HTML error page from a proxy', async () => {
  answerWith(() => Promise.resolve(new Response('<h1>502</h1>', { status: 502 })))
  expect(await join()).toEqual({ ok: false, code: 'SERVICE_UNAVAILABLE' })
})

it('says to wait when nginx itself refuses with a page', async () => {
  answerWith(() => Promise.resolve(new Response('<h1>429</h1>', { status: 429 })))
  expect(await join()).toEqual({ ok: false, code: 'RATE_LIMITED' })
})

it('passes on the reason the server gave', async () => {
  answerWith(() => Promise.resolve(Response.json({ code: 'ROOM_FULL', detail: null }, { status: 409 })))
  expect(await join()).toMatchObject({ ok: false, code: 'ROOM_FULL' })
})
