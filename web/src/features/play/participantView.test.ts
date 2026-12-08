import { describe, expect, it } from 'vitest'
import { createRoom, DEFAULT_CONFIG, makeStage } from '../../domain/engine'
import { scoresHidden } from '../../domain/selectors'
import type { RejectionCode, Room } from '../../domain/types'
import { participantView } from './participantView'

const room: Room = {
  ...createRoom({ config: { ...DEFAULT_CONFIG, name: 'Quiz' }, stages: [makeStage('s', 'Main')], teamNames: [], hostName: 'Host', code: 'QK7TD', recoveryKey: '', now: 0 }),
  phase: 'armed',
  participants: [{ id: 'me', name: 'Asha', teamId: null, status: 'active', connection: 'connected', ready: false, demo: false, joinedAt: 0 }],
}
room.round.openedAt = 100

const face = (code: RejectionCode, openedAt: number) => participantView({ room, participantId: 'me', link: 'online', pending: false, now: 0, rejection: { code, openedAt } }).face

describe('after a refused press', () => {
  it('locks the buzzer when the answer was final', () => expect(face('BUZZER_CLOSED', 100)).toBe('locked'))
  it('lets the player press again when the press never arrived', () => expect(face('UNCONFIRMED', 100)).toBe('live'))
  it('forgets it when the buzzer opens again', () => expect(face('BUZZER_CLOSED', 99)).toBe('live'))
  it('survives a code it has never heard of', () => expect(face('FROM_THE_FUTURE' as RejectionCode, 100)).toBe('locked'))
})

it('hides scores the same way for every screen, until the finish', () => {
  const hidden: Room = { ...room, config: { ...room.config, leaderboard: 'hidden' } }
  expect(scoresHidden(hidden)).toBe(true)
  expect(scoresHidden({ ...hidden, phase: 'finished' })).toBe(false)
  expect(scoresHidden({ ...room, display: { ...room.display, hideScores: true } })).toBe(true)
})
