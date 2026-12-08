import { useEffect, useState } from 'react'
import { useParams } from 'react-router'
import { useTitle } from '../../app/Shell'
import { Brand } from '../../components/ui'
import { useNow, useRoom } from '../../services/hooks'
import { normaliseCode } from '../../services/mock/mockService'
import { DisplayScreen } from './DisplayScreen'

export function DisplayPage() {
  const code = normaliseCode(useParams().code ?? '')
  // If the link drops, the room keeps showing the last good frame.
  const { room } = useRoom(code, 'display')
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

  if (!room)
    return (
      <main className="display-page display-page--empty on-desk">
        <Brand size={48} />
        <p>Waiting for an event with code {code}.</p>
      </main>
    )

  return (
    <main className="display-page" onDoubleClick={goFullScreen}>
      <h1 className="sr-only">Public screen for {room.config.name}</h1>
      <DisplayScreen room={room} now={now} />
      {hint && (
        <button type="button" className="display-page__hint" onClick={goFullScreen}>
          Full screen (or double-click)
        </button>
      )}
    </main>
  )
}
