import type { RejectionCode } from './types'

/** Every rejection says what happened and what to do next. */
export const REJECTIONS: Record<RejectionCode, { title: string; next: string }> = {
  NOT_FOUND: { title: 'No event uses that code', next: 'Check the code on your host’s screen and enter it again.' },
  EXPIRED: { title: 'That code has expired', next: 'Ask your host for the current code.' },
  SUSPENDED: { title: 'This event has been suspended', next: 'LiveLight administrators closed it. Your host can contact support.' },
  FINISHED: { title: 'This event has finished', next: 'Ask your host to share the results.' },
  BAD_PASSCODE: { title: 'Passcode does not match', next: 'It is case-sensitive. Ask your host if you are not sure.' },
  ROOM_FULL: { title: 'This event is full', next: 'Ask your host to remove an unused entry.' },
  REGISTRATION_CLOSED: { title: 'Entries are closed', next: 'Ask your host whether you can still get in, or watch as a spectator.' },
  NAME_TAKEN: { title: 'Someone already has that name', next: 'Add an initial or choose another name.' },
  NAME_INVALID: { title: 'Name needs 2 to 24 characters', next: 'Use the name your host will recognise.' },
  REMOVED: { title: 'You were removed from this event', next: 'Speak to your host if you think this was a mistake.' },
  NOT_ELIGIBLE: { title: 'You can’t buzz on this one', next: 'Wait for the next question.' },
  STALE_ROUND: { title: 'That round had already moved on', next: 'Nothing was recorded. Wait for the buzzer to open.' },
  BUZZER_CLOSED: { title: 'The buzzer was closed', next: 'Your press arrived outside an open round.' },
  BEATEN: { title: 'Someone else got in first', next: 'Stay ready in case the question reopens.' },
  PAUSED: { title: 'The event is paused', next: 'Wait for the host to resume.' },
  ALREADY_DONE: { title: 'Already done', next: 'No change was made, so nothing was counted twice.' },
  NO_ELIGIBLE: { title: 'Nobody is left to buzz', next: 'Move to the next question.' },
  UNAUTHORIZED: { title: 'Your role doesn’t include that', next: 'Ask the host to do it or to change your permissions.' },
  NOT_ALLOWED_NOW: { title: 'Not possible right now', next: 'The competition is in a different step. Check the signal bar.' },
  OFFLINE: { title: 'No connection', next: 'Nothing was sent. This device is trying to reconnect.' },
  SERVICE_UNAVAILABLE: { title: 'LiveLight isn’t responding', next: 'Your room is kept. Try again in a few seconds.' },
  MAINTENANCE: { title: 'New events are paused for maintenance', next: 'Running events are not affected. Try again later.' },
}

export function describeRejection(code: RejectionCode, detail?: string): string {
  const { title, next } = REJECTIONS[code]
  return `${detail ?? title}. ${next}`
}
