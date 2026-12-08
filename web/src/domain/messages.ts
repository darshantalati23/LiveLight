import type { RejectionCode } from './types'

/** Every rejection says what happened and what to do next. */
export const REJECTIONS: Record<RejectionCode, { title: string; next: string }> = {
  NOT_FOUND: { title: 'No event uses that code', next: 'Check the code on your host’s screen and enter it again.' },
  EXPIRED: { title: 'That code has expired', next: 'Ask your host for the current code.' },
  SUSPENDED: { title: 'This event has been suspended', next: 'It can’t be joined or played.' },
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
  INVALID: { title: 'That value isn’t allowed', next: 'Check what you entered and try again.' },
  BAD_RECOVERY_KEY: { title: 'That key doesn’t match this room', next: 'Check each character. Only the newest key works.' },
  SPECTATORS_OFF: { title: 'Spectating is switched off', next: 'The organiser hasn’t opened this event to an audience view.' },
  RATE_LIMITED: { title: 'Too many tries', next: 'Wait a minute, then try again.' },
  COMMAND_ID_CONFLICT: { title: 'That request got mixed up', next: 'Nothing was changed. Try again.' },
  BAD_ORIGIN: { title: 'This address isn’t allowed', next: 'Open LiveLight at its usual address.' },
  SERVER_ERROR: { title: 'Something went wrong on the server', next: 'Check the screen before trying again.' },
  UNCONFIRMED: { title: 'The connection dropped before this was confirmed', next: 'Check the screen to see whether it went through.' },
  SIGNED_OUT: { title: 'You’re signed out', next: 'Sign in and try again.' },
  BAD_LOGIN: { title: 'That email and password don’t match', next: 'Check both and try again.' },
  FORBIDDEN: { title: 'You don’t have permission for that', next: 'The host can change what you’re allowed to do.' },
  CONFIRM_PASSWORD: { title: 'Enter your password again', next: 'Administration needs it once an hour.' },
  BAD_CODE: { title: 'That code doesn’t work', next: 'It may have been used already or be too old. Ask for a new one.' },
  BAD_INVITATION: { title: 'This invitation no longer works', next: 'Each link works once, for a day. Ask the host for a new one.' },
  ACCOUNTS_CLOSED: { title: 'New accounts are closed', next: 'You can still play with a room code.' },
  GUESTS_OFF: { title: 'Sign in to create an event', next: 'Creating events without an account is switched off here.' },
  EMAIL_TAKEN: { title: 'That email already has an account', next: 'Sign in instead.' },
  MAINTENANCE: { title: 'New events are paused for maintenance', next: 'Running events are not affected. Try again later.' },
}

/** A newer server may send a code this page has never heard of. */
export const rejection = (code: RejectionCode) => REJECTIONS[code] ?? { title: 'That didn’t work', next: 'Check the screen and try again.' }

export function describeRejection(code: RejectionCode, detail?: string): string {
  const { title, next } = rejection(code)
  return `${detail ?? title}. ${next}`
}
