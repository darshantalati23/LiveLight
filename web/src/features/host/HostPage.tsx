import { useCallback, useMemo, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { useToast } from '../../components/Toasts'
import { Brand, Button, buttonClass, Empty } from '../../components/ui'
import { REJECTIONS } from '../../domain/messages'
import type { Actor, Command, Organizer, Permission } from '../../domain/types'
import { Missing, Shell, useTitle } from '../../app/Shell'
import { service, useRoom, useRoomSnapshot, useTimerExpiry } from '../../services/hooks'
import { useDemoPlayers } from '../../services/mock/demoPlayers'
import { normaliseCode } from '../../services/mock/mockService'
import { Console } from './Console'
import { HostContext } from './context'
import { Lobby } from './Lobby'
import { PERMISSION_LABEL, ROLE_LABEL } from './panels'
import { Results } from './Results'
import './host.css'

const HOST: Actor = { kind: 'host', id: 'host', name: 'Host' }

function HostRoom({ code, actor, organizer }: { code: string; actor: Actor; organizer?: Organizer }) {
  const { room, link } = useRoom(code, actor.id, 'host')
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const inFlight = useRef(new Set<string>())
  const isHost = actor.kind === 'host'

  useDemoPlayers(isHost ? room : null)
  useTimerExpiry(room)
  useTitle(room ? `${isHost ? 'Host' : 'Co-host'}: ${room.config.name}` : 'Host')

  const send = useCallback(
    async (command: Command) => {
      // A double click or a repeated key must not send the same command twice.
      const signature = JSON.stringify(command)
      if (inFlight.current.has(signature)) return false
      inFlight.current.add(signature)
      setBusy(true)
      const result = await service.send(code, command, actor)
      inFlight.current.delete(signature)
      setBusy(inFlight.current.size > 0)
      if (!result.ok) {
        const copy = REJECTIONS[result.code]
        toast({ tone: result.code === 'ALREADY_DONE' ? 'hold' : 'stop', title: result.detail ?? copy.title, text: copy.next })
      }
      return result.ok
    },
    [code, actor, toast],
  )

  const value = useMemo(
    () =>
      room && {
        room,
        actor,
        isHost,
        link,
        busy,
        send,
        can: (p: Permission) => isHost || !!organizer?.permissions.includes(p),
      },
    [room, actor, isHost, link, busy, send, organizer],
  )

  if (!value) return <Missing title="No room with that code">It may have been removed, or created in a different browser.</Missing>
  const { status, startedAt, phase } = value.room

  if (status === 'suspended')
    return (
      <Shell narrow>
        <Empty title="This room has been suspended" actions={<Link className={buttonClass()} to="/workspace">Your events</Link>}>
          LiveLight administrators froze it. Scores and history are kept as they were. Contact support to have it reviewed.
        </Empty>
      </Shell>
    )

  return (
    <HostContext.Provider value={value}>
      {status === 'finished' ? <Results /> : !startedAt && phase === 'lobby' ? <Lobby /> : <Console />}
    </HostContext.Provider>
  )
}

export function HostPage() {
  const code = normaliseCode(useParams().code ?? '')
  const room = useRoomSnapshot(code)
  if (room?.status === 'expired')
    return <Missing title="This event can no longer be recovered">Its retention period has ended and its history has been removed.</Missing>
  return <HostRoom code={code} actor={HOST} />
}

export function CohostPage() {
  const params = useParams()
  const code = normaliseCode(params.code ?? '')
  const room = useRoomSnapshot(code)
  const organizer = room?.organizers.find((o) => o.token === params.token)
  const actor = useMemo<Actor | null>(() => (organizer ? { kind: 'moderator', id: organizer.id, name: organizer.name } : null), [organizer?.id, organizer?.name])
  const toast = useToast()
  useTitle('Co-host invitation')

  if (!room || !organizer || !actor)
    return <Missing title="This invitation is no longer active">The host may have withdrawn it. Ask them for a new link.</Missing>

  if (!organizer.accepted)
    return (
      <main className="page page--narrow stack">
        <Brand size={20} />
        <h1>Help run “{room.config.name}”</h1>
        <p>
          {organizer.name}, you’re invited as <strong>{ROLE_LABEL[organizer.role]}</strong>. You’ll be able to:
        </p>
        <ul className="invite-list">
          {organizer.permissions.map((p) => (
            <li key={p}>{PERMISSION_LABEL[p]}</li>
          ))}
        </ul>
        <div>
          <Button
            variant="go"
            size="lg"
            onClick={async () => {
              const result = await service.send(code, { type: 'organizer.accept', token: organizer.token }, { kind: 'participant', id: organizer.id, name: organizer.name })
              if (!result.ok) toast({ tone: 'stop', title: result.detail ?? REJECTIONS[result.code].title, text: REJECTIONS[result.code].next })
            }}
          >
            Accept and open the desk
          </Button>
        </div>
        <p className="small muted">Only accept if you know the host. Anyone with this link can act with these permissions.</p>
      </main>
    )

  return <HostRoom code={code} actor={actor} organizer={organizer} />
}
