import { useCallback, useEffect, useRef, useState } from 'react'
import { Navigate, useParams } from 'react-router'
import { Check, Dialog, StandingsList } from '../../components/ui'
import { activeParticipants, contestantIdOf, isTeamEvent, participantById, standings, teamById } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { Missing, useTitle } from '../../app/Shell'
import { service, tabId, useNow, useRoom, useStored } from '../../services/hooks'
import { normaliseCode } from '../../services/mock/mockService'
import { ParticipantScreen } from './ParticipantScreen'
import { participantView } from './participantView'
import type { ViewInput } from './participantView'

function beep(frequency: number) {
  try {
    const context = new AudioContext()
    const oscillator = context.createOscillator()
    const gain = context.createGain()
    oscillator.frequency.value = frequency
    gain.gain.setValueAtTime(0.12, context.currentTime)
    gain.gain.exponentialRampToValueAtTime(0.001, context.currentTime + 0.18)
    oscillator.connect(gain).connect(context.destination)
    oscillator.start()
    oscillator.stop(context.currentTime + 0.2)
    oscillator.onended = () => void context.close()
  } catch {
    // Sound is optional; the screen already says everything.
  }
}

export function PlayPage() {
  const code = normaliseCode(useParams().code ?? '')
  const [me] = useState(() => tabId(code))
  const { room, link } = useRoom(code, me)
  const [pending, setPending] = useState(false)
  const [rejection, setRejection] = useState<ViewInput['rejection']>(null)
  const [more, setMore] = useState(false)
  const [sound, setSound] = useStored('sound', false)
  const [vibrate, setVibrate] = useStored('vibrate', false)
  const now = useNow(!!room?.timer?.endsAt)
  const participant = room ? participantById(room, me) : undefined
  const joined = !!participant
  const name = participant?.name ?? 'Player'
  const inFlight = useRef(false)
  useTitle(room?.config.name ?? 'Play')

  // Tell the server we're here, again after every reconnect, and when leaving.
  useEffect(() => {
    if (!joined || link !== 'online') return
    void service.send(code, { type: 'presence', participantId: me, connection: 'connected' }, { kind: 'participant', id: me, name })
    const leave = () => service.leave(code, me)
    window.addEventListener('pagehide', leave)
    return () => window.removeEventListener('pagehide', leave)
  }, [joined, link, code, me, name])

  const view = room && joined ? participantView({ room, participantId: me, link, pending, rejection, now }) : null

  const live = view?.face === 'live'
  const won = view?.face === 'mine'
  useEffect(() => {
    if (!live && !won) return
    if (sound) beep(won ? 880 : 520)
    if (vibrate) navigator.vibrate?.(won ? [40, 40, 120] : 60)
  }, [live, won, sound, vibrate])

  const buzz = useCallback(async () => {
    if (!room || inFlight.current) return
    inFlight.current = true
    const { question, attempt } = room.round
    setPending(true)
    setRejection(null)
    if (vibrate) navigator.vibrate?.(35)
    const result = await service.send(code, { type: 'buzz', participantId: me, question, attempt }, { kind: 'participant', id: me, name })
    // A second press of an accepted buzz is not a failure worth showing.
    if (!result.ok && result.code !== 'ALREADY_DONE') setRejection({ code: result.code, question, attempt })
    setPending(false)
    inFlight.current = false
  }, [room, code, me, name, vibrate])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.code !== 'Space' || e.repeat || !live || more || (e.target instanceof Element && e.target.closest('button, input, select, textarea, a'))) return
      e.preventDefault()
      void buzz()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [live, more, buzz])

  if (!room) return <Missing title="That event isn’t here">Check the code with your host. In this prototype, events exist only in the browser that created them.</Missing>
  if (!view) return <Navigate to={`/join/${code}`} replace />

  return (
    <main className="phone-page">
      <ParticipantScreen view={view} onBuzz={buzz} onMore={() => setMore(true)} />
      <Dialog title="Standings & settings" open={more} onClose={() => setMore(false)}>
        <PlayerDetails room={room} me={me} hidden={view.score === null && view.scoreNote.startsWith('Scores')} />
        <h3>This phone</h3>
        <Check label="Sound" hint="A short tone when the buzzer opens and when you’re first." checked={sound} onChange={setSound} />
        <Check label="Vibration" hint="Not every phone supports it." checked={vibrate} onChange={setVibrate} />
      </Dialog>
    </main>
  )
}

function PlayerDetails({ room, me, hidden }: { room: Room; me: string; hidden: boolean }) {
  const participant = participantById(room, me)!
  const team = teamById(room, participant.teamId)
  const mine = room.log.filter((l) => l.kind === 'buzz' && l.participantId === me && !l.practice)
  return (
    <>
      {hidden ? (
        <p className="muted">Scores will be revealed when your host shows them.</p>
      ) : (
        <StandingsList rows={standings(room)} highlight={contestantIdOf(room, participant)} limit={10} />
      )}
      {isTeamEvent(room) && team && (
        <>
          <h3>{team.name}</h3>
          <ul>
            {activeParticipants(room)
              .filter((p) => p.teamId === team.id)
              .map((p) => (
                <li key={p.id}>
                  {p.name}
                  {p.id === me && ' (you)'}
                  {team.captainId === p.id && <span className="tag"> Captain</span>}
                </li>
              ))}
          </ul>
        </>
      )}
      <p className="small muted">
        You have buzzed {mine.length} {mine.length === 1 ? 'time' : 'times'} in this event.
      </p>
    </>
  )
}
