import { useCallback, useEffect, useRef, useState } from 'react'
import { Navigate, useParams } from 'react-router'
import { Button, Check, Dialog, StandingsList } from '../../components/ui'
import { useToast } from '../../components/Toasts'
import { describeRejection } from '../../domain/messages'
import { activeParticipants, contestantIdOf, isTeamEvent, participantById, scoresHidden, standings, teamById } from '../../domain/selectors'
import type { Room } from '../../domain/types'
import { Connecting, Missing, useTitle } from '../../app/Shell'
import { useConnection, useNow, useStored } from '../../services/hooks'
import { normaliseCode } from '../../domain/roomCode'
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
  const { room, link, degraded, me, refused, send } = useConnection(code, 'participant')
  const toast = useToast()
  const [pending, setPending] = useState(false)
  const [rejection, setRejection] = useState<ViewInput['rejection']>(null)
  const [more, setMore] = useState(false)
  const [teamBusy, setTeamBusy] = useState(false)
  const [sound, setSound] = useStored('sound', false)
  const [vibrate, setVibrate] = useStored('vibrate', false)
  const now = useNow(!!room?.timer?.endsAt)
  const participant = room && me ? participantById(room, me) : undefined
  const inFlight = useRef(false)
  useTitle(room?.config.name ?? 'Play')

  const view = room && me && participant ? participantView({ room, participantId: me, link, pending, rejection, now }) : null

  const live = view?.face === 'live'
  const won = view?.face === 'mine'
  useEffect(() => {
    if (!live && !won) return
    if (sound) beep(won ? 880 : 520)
    if (vibrate) navigator.vibrate?.(won ? [40, 40, 120] : 60)
  }, [live, won, sound, vibrate])

  const buzz = useCallback(async () => {
    if (!room || !me || inFlight.current) return
    inFlight.current = true
    const { id: roundId, question, attempt, openedAt } = room.round
    setPending(true)
    setRejection(null)
    if (vibrate) navigator.vibrate?.(35)
    try {
      const result = await send({ type: 'buzz', roundId, participantId: me, question, attempt })
      // A second press of an accepted buzz is not a failure worth showing.
      if (!result.ok && result.code !== 'ALREADY_DONE') setRejection({ code: result.code, openedAt })
    } finally {
      // Whatever happens, the buzzer must not stay stuck on "Sending".
      setPending(false)
      inFlight.current = false
    }
  }, [room, me, send, vibrate])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.code !== 'Space' || e.repeat || !live || more || (e.target instanceof Element && e.target.closest('button, input, select, textarea, a'))) return
      e.preventDefault()
      void buzz()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [live, more, buzz])

  if (refused === 'UNAUTHORIZED') return <Navigate to={`/join/${code}`} replace />
  if (refused) return <Missing title="That event isn’t here">Check the code with your host.</Missing>
  if (!view || !room || !participant) return <Connecting link={link} />

  // Lets the host see that this phone works and its owner is looking at it.
  const readyButton = room.phase === 'lobby' && participant.status === 'active' && link === 'online' && (
    <Button aria-pressed={participant.ready} icon={participant.ready ? 'check' : undefined} onClick={() => void send({ type: 'ready', participantId: participant.id, ready: !participant.ready })}>
      {participant.ready ? 'Ready' : 'I’m ready'}
    </Button>
  )

  const teamPicker = room.myEligibility?.selfSelectTeams && (
    <label className="small">
      Your team
      <select className="select select--sm" value={participant.teamId ?? ''} disabled={teamBusy || link !== 'online'}
        onChange={async (event) => {
          setTeamBusy(true)
          try {
            const result = await send({ type: 'team.select', teamId: event.target.value })
            if (!result.ok) toast({ tone: 'stop', title: describeRejection(result.code, result.detail) })
          } finally {
            setTeamBusy(false)
          }
        }}>
        <option value="" disabled>Choose a team</option>
        {room.teams.map((team) => <option key={team.id} value={team.id}>{team.name}</option>)}
      </select>
    </label>
  )

  return (
    <main className="phone-page">
      <ParticipantScreen view={view} slow={degraded} onBuzz={buzz} onMore={() => setMore(true)} action={<>{teamPicker}{readyButton}</>} />
      <Dialog title="Standings & settings" open={more} onClose={() => setMore(false)}>
        <PlayerDetails room={room} me={participant.id} />
        <h3>This phone</h3>
        <Check label="Sound" hint="A short tone when the buzzer opens and when you’re first." checked={sound} onChange={setSound} />
        <Check label="Vibration" hint="Not every phone supports it." checked={vibrate} onChange={setVibrate} />
      </Dialog>
    </main>
  )
}

function PlayerDetails({ room, me }: { room: Room; me: string }) {
  const participant = participantById(room, me)!
  const team = teamById(room, participant.teamId)
  const buzzes = room.myBuzzes ?? room.log.filter((l) => l.kind === 'buzz' && l.participantId === me && !l.practice).length
  return (
    <>
      {scoresHidden(room) ? (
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
        You have buzzed {buzzes} {buzzes === 1 ? 'time' : 'times'} in this event.
      </p>
    </>
  )
}
