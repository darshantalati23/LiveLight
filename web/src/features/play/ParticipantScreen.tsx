import type { ReactNode } from 'react'
import { Button, SignalBar, Status } from '../../components/ui'
import { Buzzer } from './Buzzer'
import type { ParticipantView } from './participantView'
import './play.css'

/** `slow`: live updates may lag (ConnectionState.degraded). Presses still count; only the screen may be late. */
export function ParticipantScreen({ view, slow, onBuzz, onMore, banner, action }: { view: ParticipantView; slow?: boolean; onBuzz?: () => void; onMore?: () => void; banner?: ReactNode; action?: ReactNode }) {
  return (
    <div className="phone on-desk" data-face={view.face}>
      <SignalBar tone={view.tone} progress={view.progress} segments={16} />
      <header className="phone__head">
        <div className="grow">
          <p className="phone__event">{view.eventName}</p>
          <p className="phone__who">
            {view.name}
            {view.team && <span> · {view.team}</span>}
          </p>
        </div>
        <Status tone={view.link === 'online' ? (slow ? 'warn' : 'ok') : view.link === 'recovering' ? 'warn' : 'bad'}>
          {view.link === 'online' ? (slow ? 'Slow updates' : 'Connected') : view.link === 'recovering' ? 'Reconnecting' : 'Offline'}
        </Status>
      </header>

      <div className="phone__state" role="status" aria-live="assertive" aria-atomic="true">
        <p className="phone__eyebrow">{view.eyebrow}</p>
        <h1>{view.headline}</h1>
        <p>{view.detail}</p>
        {banner}
      </div>

      <div className="phone__buzzer">
        <Buzzer face={view.face} label={view.faceLabel} onPress={onBuzz} />
        {action && <div className="phone__action">{action}</div>}
      </div>

      <footer className="phone__foot">
        <p className="grow">
          {view.score === null ? (
            <span className="muted-desk">{view.scoreNote}</span>
          ) : (
            <>
              <strong className="phone__score num">{view.score}</strong> points
              {view.rank && <span className="muted-desk"> · {view.rank}</span>}
            </>
          )}
        </p>
        <Button size="sm" icon="list" onClick={onMore}>
          Standings & settings
        </Button>
      </footer>
    </div>
  )
}
