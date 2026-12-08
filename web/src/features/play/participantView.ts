/**
 * Turns an authoritative snapshot into exactly what one phone should say.
 * Pure, so the state gallery and tests can drive the same screen.
 */
import {
  activeStage,
  anyPoints,
  buzzLabel,
  contestantIdOf,
  contestantName,
  featuredBuzz,
  ineligibility,
  ineligibilityReason,
  isTeamEvent,
  participantById,
  scoresHidden,
  signed,
  standings,
  teamById,
  timerRemaining,
} from '../../domain/selectors'
import { rejection as describe } from '../../domain/messages'
import type { RejectionCode, Room } from '../../domain/types'
import type { Tone } from '../../components/ui'
import type { Link } from '../../services/competitionService'

export type BuzzerFace = 'idle' | 'live' | 'sending' | 'mine' | 'right' | 'locked' | 'nolink'

export interface ParticipantView {
  eventName: string
  name: string
  team: string | null
  link: Link
  eyebrow: string
  headline: string
  detail: string
  tone: Tone
  progress: number
  face: BuzzerFace
  faceLabel: string
  /** null when the organiser hides scores from players. */
  score: number | null
  rank: string | null
  scoreNote: string
}

export interface ViewInput {
  room: Room
  participantId: string
  link: Link
  /** A buzz sent but not yet answered by the server. */
  pending: boolean
  /** `openedAt` ties it to one opening of the buzzer, so it disappears with the next. */
  rejection: { code: RejectionCode; openedAt: number | null } | null
  now: number
}

/** The press never counted, so the player may try again. Anything else is final for this opening. */
const RETRY: RejectionCode[] = ['OFFLINE', 'UNCONFIRMED', 'SERVICE_UNAVAILABLE', 'SERVER_ERROR', 'RATE_LIMITED']

type StatePart = Pick<ParticipantView, 'headline' | 'detail' | 'tone' | 'face' | 'faceLabel'>

const part = (headline: string, detail: string, tone: Tone, face: BuzzerFace, faceLabel: string): StatePart => ({
  headline,
  detail,
  tone,
  face,
  faceLabel,
})

const ordinal = (n: number) => `${n}${['th', 'st', 'nd', 'rd'][n % 100 > 10 && n % 100 < 14 ? 0 : n % 10 < 4 ? n % 10 : 0]}`

function state({ room, participantId, link, pending, rejection }: ViewInput): StatePart {
  const me = participantById(room, participantId)
  const { round, phase } = room

  if (link === 'offline')
    return part('No connection', 'Your buzzer can’t send. Stay on this page and it reconnects by itself.', 'stop', 'nolink', 'No link')
  if (link === 'recovering')
    return part('Reconnecting…', 'Catching up on what happened while you were away.', 'hold', 'nolink', 'Wait')
  if (room.status === 'suspended')
    return part('Event suspended', 'This room has been closed.', 'stop', 'locked', 'Closed')
  if (!me || me.status === 'removed')
    return part('You were removed', 'Speak to your host if you think this was a mistake.', 'stop', 'locked', 'Removed')
  if (me.status === 'pending')
    return part('Waiting for approval', 'Your host lets people in one by one. This screen updates itself.', 'hold', 'idle', 'Wait')
  if (me.status === 'suspended')
    return part('Buzzer paused for you', 'The host has suspended your entry. Ask them to restore it.', 'stop', 'locked', 'Locked')
  if (phase === 'finished') return part('That’s the finish', scoresHidden(room) ? 'Thanks for playing.' : 'Thanks for playing. Final standings are below.', 'ink', 'idle', 'Done')
  if (room.paused) return part('Paused', 'The host has paused the event.', 'hold', 'locked', 'Paused')

  const mine = contestantIdOf(room, me)
  const myBuzz = round.buzzes.find((b) => b.participantId === me.id)
  const teamBuzz = isTeamEvent(room) ? round.buzzes.find((b) => b.contestantId === mine) : undefined

  if (pending && !myBuzz) return part('Sending your buzz…', 'Waiting for the server to confirm. Not a win yet.', 'hold', 'sending', 'Sending')

  const own = myBuzz ?? teamBuzz
  if (own) {
    const who = own.participantId === me.id ? null : participantById(room, own.participantId)?.name
    const points = own.points ? ` ${signed(own.points)}` : ''
    switch (own.state) {
      case 'answering':
        return who
          ? part('Your team is answering', `${who} buzzed for you.`, 'hold', 'locked', 'Team in')
          : part('You’re in. Answer now', (own.position ?? 1) === 1 ? 'The server accepted your buzz first.' : 'It’s your turn in the queue.', 'hold', 'mine', 'You')
      case 'queued': {
        const position = round.buzzes.indexOf(own) + 1
        return part(`You’re ${ordinal(position)} in line`, 'You get a turn if the answers before you miss.', 'hold', 'mine', `#${position}`)
      }
      case 'correct':
        return part(`Correct${points}`, 'Nice one. Wait for the next question.', 'go', 'right', 'Correct')
      case 'partial':
        return part(`Part marks${points}`, 'The host gave partial credit.', 'go', 'right', 'Partial')
      case 'incorrect':
        if (phase !== 'armed') return part(`Not this time${points}`, 'You can’t buzz again on this question.', 'stop', 'locked', 'Locked')
        break
      case 'void':
        if (phase !== 'armed') return part('Attempt voided', 'The host cancelled it. No points changed.', 'hold', 'idle', 'Voided')
        break
      case 'pass':
        return part('Passed', 'Your opportunity has ended.', 'hold', 'locked', 'Wait')
      case 'skipped':
        return part('Not needed', 'The question was settled before your turn.', 'off', 'idle', 'Wait')
    }
  }

  const position = room.myEligibility?.position
  if (position && phase === 'capturing')
    return part(`You’re ${ordinal(position)} in line`, 'The server is still collecting buzzes.', 'hold', 'locked', `#${position}`)
  if (position && phase === 'answering' && position > (featuredBuzz(room)?.position ?? 0))
    return part(`You’re ${ordinal(position)} in line`, 'Wait for your possible answer opportunity.', 'hold', 'locked', `#${position}`)

  if (rejection && rejection.openedAt === round.openedAt && RETRY.includes(rejection.code)) {
    if (phase === 'armed' || phase === 'capturing') return part('Press again', 'Your last press didn’t get through. The buzzer is still open.', 'go', 'live', 'Buzz')
  } else if (rejection && rejection.openedAt === round.openedAt && phase !== 'resolved') {
    const winner = rejection.code === 'BEATEN' ? featuredBuzz(room) : undefined
    return part(
      winner ? `${buzzLabel(room, winner).name} got in first` : 'Buzz not accepted',
      winner ? describe('BEATEN').next : `${describe(rejection.code).title}. ${describe(rejection.code).next}`,
      'stop',
      'locked',
      'Locked',
    )
  }

  const featured = featuredBuzz(room)

  if (phase === 'answering' && featured) {
    const { name, team } = buzzLabel(room, featured)
    return part((featured.position ?? 1) > 1 ? `${team ?? name} is next` : `${team ?? name} buzzed first`, team ? `${name} is answering.` : 'They’re answering now.', 'stop', 'locked', 'Locked')
  }

  if (activeStage(room).status === 'completed') return part('Stage complete', 'Wait for the host to announce the next stage.', 'off', 'idle', 'Wait')
  if (phase === 'resolved') {
    if (featured && (round.outcome === 'correct' || round.outcome === 'partial'))
      return part(`${featured.contestantName ?? contestantName(room, featured.contestantId)} scored`, 'Wait for the next question.', 'off', 'idle', 'Wait')
    return part('Round closed', 'Wait for the host. The question may reopen.', 'off', 'idle', 'Wait')
  }

  const why = ineligibility(room, me.id)
  const blocked = room.myEligibility ? room.myEligibility.blocked : why && ineligibilityReason(room, me.id, why)
  if (blocked && (phase === 'armed' || phase === 'capturing' || phase === 'ready' || phase === 'lobby'))
    return part('You can’t buzz', blocked, 'stop', 'locked', 'Locked')

  if (phase === 'armed' || phase === 'capturing')
    return part(
      'Buzz now',
      round.attempt > 1 ? 'The question has reopened. This is a fresh chance.' : round.practice ? 'Practice press. No points.' : 'The buzzer is open.',
      'go',
      'live',
      'Buzz',
    )
  if (phase === 'lobby') return part('You’re in', 'Keep this page open. Your host will start soon.', 'off', 'idle', 'Wait')
  return part('Get ready', 'Listen to the question. The buzzer is closed.', 'off', 'idle', 'Wait')
}

/** A missing host only matters when the player is waiting on them. */
function withHostAway(room: Room, own: StatePart): StatePart {
  if (!room.hostAway || own.face !== 'idle' || room.phase === 'finished') return own
  return part('Host connection interrupted', 'Hang on. Your place and score are safe.', 'hold', 'idle', 'Wait')
}

export function participantView(input: ViewInput): ParticipantView {
  const { room, participantId, link, now } = input
  const me = participantById(room, participantId)
  const contestant = me ? contestantIdOf(room, me) : null
  const hidden = scoresHidden(room)
  const mine = contestant ? standings(room).find((s) => s.contestantId === contestant) : undefined
  const current = withHostAway(room, state(input))
  const timed = room.timer && current.tone !== 'off' && link === 'online'

  return {
    ...current,
    eventName: room.config.name,
    name: me?.name ?? 'You',
    team: isTeamEvent(room) ? (teamById(room, me?.teamId ?? null)?.name ?? 'No team yet') : null,
    link,
    eyebrow: room.round.practice
      ? 'Practice round · no points'
      : room.phase === 'lobby'
        ? 'Waiting room'
        : room.phase === 'finished'
          ? 'Final'
          : `${activeStage(room).name !== 'Main round' ? `${activeStage(room).name} · ` : ''}Question ${room.round.question}${room.round.attempt > 1 ? ` · attempt ${room.round.attempt}` : ''}`,
    progress: timed ? timerRemaining(room, now) / room.timer!.totalMs : 1,
    score: hidden || !mine ? null : mine.score,
    rank: hidden || !mine || !anyPoints(room) ? null : `${mine.tied ? 'Joint ' : ''}${ordinal(mine.rank)}`,
    scoreNote: hidden ? 'Scores are hidden for now' : mine ? '' : 'No score yet',
  }
}
