/** Every important state, drawn by the production components. */
import type { ReactNode } from 'react'
import { Scaled } from '../../components/Scaled'
import { Empty, Notice } from '../../components/ui'
import { REJECTIONS } from '../../domain/messages'
import type { RejectionCode, Room } from '../../domain/types'
import { DisplayScreen } from '../display/DisplayScreen'
import type { AutoScene } from '../display/DisplayScreen'
import { HostContext } from '../host/context'
import { Desk } from '../host/Desk'
import '../host/host.css'
import { ParticipantScreen } from '../play/ParticipantScreen'
import { participantView } from '../play/participantView'
import type { ViewInput } from '../play/participantView'
import { arm, award, base, buzz, close, finish, judge, ME, pause, pipe, practice, reopen, scored, start } from './fixtures'

const phone = (label: string, room: Room, extra: Partial<ViewInput> = {}) => ({ label, input: { room, participantId: ME, link: 'online', pending: false, rejection: null, now: Date.now(), ...extra } as ViewInput })

function participantStates() {
  const ready = scored()
  const armed = pipe(ready, arm)
  const mine = pipe(armed, buzz(0))
  const theirs = pipe(armed, buzz(1))
  const approval = pipe(base({ requireApproval: true }))
  return [
    phone('Waiting lobby', base()),
    phone('Awaiting approval', approval),
    phone('Waiting for the next round', ready),
    phone('Practice round', pipe(base(), practice)),
    phone('Buzzer armed', armed),
    phone('Buzz sent, not yet confirmed', armed, { pending: true }),
    phone('Accepted winning buzz', mine),
    phone('Someone else won', theirs),
    phone('Server rejected the press', armed, { rejection: { code: 'BUZZER_CLOSED', openedAt: armed.round.openedAt } }),
    phone('Ranked: queued', pipe(base({}, { mode: 'ranked' }), start, arm, buzz(1), buzz(0))),
    phone('Answer correct', pipe(mine, judge('correct'))),
    phone('Answer incorrect', pipe(mine, judge('incorrect'))),
    phone('Attempt voided', pipe(mine, judge('void'))),
    phone('Reopened: not eligible', pipe(mine, judge('incorrect'), reopen)),
    phone('Not captain', pipe(base({ participation: 'team', teamPolicy: 'captain' }), start, arm), { participantId: 'fx-4' }),
    phone('Round closed', pipe(armed, close)),
    phone('Paused', pipe(armed, pause)),
    phone('Scores hidden', pipe(base({ leaderboard: 'hidden' }), start)),
    phone('Host connection interrupted', { ...ready, hostAway: true }),
    phone('Connection interrupted', armed, { link: 'offline' }),
    phone('Recovering state', armed, { link: 'recovering' }),
    phone('Event finished', pipe(ready, finish)),
  ]
}

function deskStates(): { label: string; room: Room; link?: 'offline' }[] {
  const ready = scored()
  const armed = pipe(ready, arm)
  const answering = pipe(armed, buzz(1))
  return [
    { label: 'Waiting: open the buzzer', room: ready },
    { label: 'Armed', room: armed },
    { label: 'Winner: adjudicate', room: answering },
    { label: 'Ranked queue', room: pipe(base({}, { mode: 'ranked' }), start, arm, buzz(1), buzz(2), buzz(0), judge('incorrect')) },
    { label: 'Rebound: reopen first', room: pipe(base({}, { mode: 'rebound' }), start, arm, buzz(2), judge('incorrect')) },
    { label: 'Reopened attempt', room: pipe(base({}, { mode: 'rebound' }), start, arm, buzz(2), judge('incorrect'), reopen) },
    { label: 'Correct: next question', room: pipe(answering, judge('correct')) },
    { label: 'Paused', room: pipe(armed, pause) },
    { label: 'No eligible participants', room: pipe(base({}, {}, 1), start, award(0, 5), arm, buzz(0), judge('incorrect')) },
    { label: 'Host connection lost', room: armed, link: 'offline' },
  ]
}

const SCENES: { label: string; scene: AutoScene; room: () => Room }[] = [
  { label: 'Welcome', scene: 'welcome', room: () => base() },
  { label: 'Join code', scene: 'join', room: () => base() },
  { label: 'Participants joining', scene: 'lobby', room: () => base() },
  { label: 'Stage title', scene: 'stage', room: scored },
  { label: 'Buzzer armed', scene: 'armed', room: () => pipe(scored(), arm) },
  { label: 'Countdown', scene: 'armed', room: () => { const r = pipe(base({ questionSeconds: 20 }), start, arm); return { ...r, timer: { ...r.timer!, endsAt: null, remainingMs: 7000 } } } },
  { label: 'Winner', scene: 'winner', room: () => pipe(scored(), arm, buzz(1)) },
  { label: 'Leaderboard', scene: 'leaderboard', room: scored },
  { label: 'Intermission', scene: 'intermission', room: scored },
  { label: 'Scores hidden', scene: 'hidden', room: scored },
  { label: 'Podium', scene: 'podium', room: () => pipe(scored(), finish) },
  { label: 'Completed', scene: 'completed', room: () => pipe(scored(), finish) },
]

const ERRORS: RejectionCode[] = ['NOT_FOUND', 'EXPIRED', 'BAD_PASSCODE', 'ROOM_FULL', 'REGISTRATION_CLOSED', 'NAME_TAKEN', 'NAME_INVALID', 'REMOVED', 'STALE_ROUND', 'BEATEN', 'ALREADY_DONE', 'UNAUTHORIZED', 'PAUSED', 'NO_ELIGIBLE', 'OFFLINE', 'SERVICE_UNAVAILABLE', 'SUSPENDED', 'MAINTENANCE']

const frozen = (room: Room, link: 'online' | 'offline'): ReactNode => (
  <HostContext.Provider value={{ room, actor: { kind: 'host', id: 'host', name: 'Host' }, isHost: true, can: () => true, link, busy: false, send: async () => false }}>
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column', background: 'var(--paper)' }}>
      <Desk onFinish={() => {}} onStageEnd={() => {}} />
    </div>
  </HostContext.Provider>
)

export function States() {
  return (
    <>
      <p className="lab__lede">These are the production components fed with rooms the engine produced. Timers are frozen for the gallery.</p>

      <section className="section">
        <h2>Player phone</h2>
        <div className="lab__phones">
          {participantStates().map(({ label, input }) => (
            <figure key={label}>
              <Scaled width={360} height={700} label={label} className="lab__frame">
                <div className="lab__phonebox"><ParticipantScreen view={participantView(input)} /></div>
              </Scaled>
              <figcaption>{label}</figcaption>
            </figure>
          ))}
        </div>
      </section>

      <section className="section">
        <h2>Host desk</h2>
        <div className="lab__desks">
          {deskStates().map(({ label, room, link }) => (
            <figure key={label}>
              <Scaled width={860} height={640} label={label} className="lab__frame">
                {frozen(room, link ?? 'online')}
              </Scaled>
              <figcaption>{label}</figcaption>
            </figure>
          ))}
        </div>
      </section>

      <section className="section">
        <h2>Projector scenes</h2>
        <div className="lab__desks">
          {SCENES.map(({ label, scene, room }) => (
            <figure key={label}>
              <Scaled width={960} height={540} label={label} className="lab__frame">
                <DisplayScreen room={room()} scene={scene} now={Date.now()} />
              </Scaled>
              <figcaption>{label}</figcaption>
            </figure>
          ))}
        </div>
      </section>

      <section className="section">
        <h2>Errors and rejections</h2>
        <div className="lab__errors">
          {ERRORS.map((code) => (
            <Notice key={code} tone={code === 'ALREADY_DONE' || code === 'PAUSED' ? 'hold' : 'stop'} title={REJECTIONS[code].title}>
              {REJECTIONS[code].next}
            </Notice>
          ))}
        </div>
      </section>

      <section className="section">
        <h2>Empty and loading</h2>
        <div className="lab__errors">
          <Empty title="No one has joined yet">Share the room code or QR. People appear here the moment they join.</Empty>
          <Empty title="No completed events yet">Results appear here after you finish a competition.</Empty>
          <p className="muted" role="status">Loading…</p>
          <Notice tone="hold" title="Event history is unavailable right now">Your events are not lost. Live competitions are unaffected.</Notice>
        </div>
      </section>
    </>
  )
}
