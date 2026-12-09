import { useEffect, useState } from 'react'
import { useParams } from 'react-router'
import { useTitle } from '../../app/Shell'
import { Brand } from '../../components/ui'
import { useConnection, useNow } from '../../services/hooks'
import { normaliseCode } from '../../domain/roomCode'
import { DisplayScreen } from './DisplayScreen'

export function DisplayPage() {
  const code = normaliseCode(useParams().code ?? '')
  // If the link drops, the room keeps showing the last good frame.
  const { room, link, degraded, refused } = useConnection(code, 'display')
  const now = useNow(!!room?.timer?.endsAt)
  const [hint, setHint] = useState(true)
  useTitle(room ? `Screen: ${room.config.name}` : 'Screen')

  useEffect(() => {
    const t = setTimeout(() => setHint(false), 5000)
    return () => clearTimeout(t)
  }, [])

  const goFullScreen = () => {
    setHint(false)
    if (document.fullscreenElement) void document.exitFullscreen()
    else void document.documentElement.requestFullscreen?.()
  }

  if (!room || refused)
    return (
      <main className="display-page display-page--empty on-desk">
        <Brand size={48} />
        <p role="status">
          {refused === 'SPECTATORS_OFF'
            ? 'This event has no audience view. Open the big screen from the host’s own browser.'
            : refused
              ? `No event uses the code ${code}.`
              : link === 'offline'
                ? 'Can’t reach LiveLight. Trying again…'
                : `Connecting to ${code}…`}
        </p>
      </main>
    )

  return (
    <main className="display-page" onDoubleClick={goFullScreen}>
      <h1 className="sr-only">Public screen for {room.config.name}</h1>
      <DisplayScreen room={room} now={now} />
      {link !== 'online' && <p className="display-page__link" role="status">Reconnecting. This may be out of date.</p>}
      {link === 'online' && degraded && <p className="display-page__link" role="status">Updates may be a second late.</p>}
      {hint && (
        <button type="button" className="display-page__hint" onClick={goFullScreen}>
          Full screen (or double-click)
        </button>
      )}
    </main>
  )
}
