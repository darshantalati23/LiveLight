import { useCallback, useMemo, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { useToast } from '../../components/Toasts'
import { buttonClass, Empty } from '../../components/ui'
import { rejection } from '../../domain/messages'
import { answeringBuzz } from '../../domain/selectors'
import type { Actor, Command, Organizer, Permission } from '../../domain/types'
import { Connecting, Missing, Shell, useTitle } from '../../app/Shell'
import { service, useConnection } from '../../services/hooks'
import { normaliseCode } from '../../domain/roomCode'
import { Console } from './Console'
import { HostContext } from './context'
import { Lobby } from './Lobby'
import { Results } from './Results'
import './host.css'

const HOST: Actor = { kind: 'host', id: 'host', name: 'Host' }

/** @param invited the demonstration's co-host. The real server says who a co-host is in `room.you` */
export function HostRoom({ code, actor, organizer: invited, role = 'host' }: { code: string; actor: Actor; organizer?: Organizer; role?: 'host' | 'cohost' }) {
  const { room, link, degraded, refused, send: transmit } = useConnection(code, role, invited?.token)
  const organizer = invited ?? room?.you
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  const inFlight = useRef(new Set<string>())
  const isHost = actor.kind === 'host'

  useTitle(room ? `${isHost ? 'Host' : 'Co-host'}: ${room.config.name}` : 'Host')

  const send = useCallback(
    async (command: Command) => {
      if (room && (command.type === 'timer.start' || command.type === 'timer.toggle' || command.type === 'timer.add'))
        command = { ...command, stageId: room.activeStageId, roundId: room.round.id, buzzId: answeringBuzz(room)?.id }
      // A double click or a repeated key must not send the same command twice.
      const signature = JSON.stringify(command)
      if (inFlight.current.has(signature)) return false
      inFlight.current.add(signature)
      setBusy(true)
      try {
        const result = await transmit(command)
        if (!result.ok) {
          const copy = rejection(result.code)
          toast({ tone: result.code === 'ALREADY_DONE' ? 'hold' : 'stop', title: result.detail ?? copy.title, text: copy.next })
        }
        return result.ok
      } finally {
        inFlight.current.delete(signature)
        setBusy(inFlight.current.size > 0)
      }
    },
    [room, transmit, toast],
  )

  const value = useMemo(
    () =>
      room && {
        room,
        actor,
        isHost,
        organizer,
        link,
        degraded,
        busy,
        send,
        can: (p: Permission) => isHost || !!organizer?.permissions.includes(p),
      },
    [room, actor, isHost, link, degraded, busy, send, organizer],
  )

  if (refused === 'UNAUTHORIZED' && role === 'cohost')
    return (
      <Shell narrow>
        <Empty title="You no longer have access to this competition" actions={<Link className={buttonClass()} to="/">Home</Link>}>
          The host may have removed you or sent you a newer link. Ask them for a new invitation if you still need to help.
        </Empty>
      </Shell>
    )
  if (refused === 'UNAUTHORIZED')
    return (
      <Shell narrow>
        <Empty title="This browser isn’t hosting that room" actions={<><Link className={buttonClass({ variant: 'primary' })} to={`/recover?code=${code}`}>Use the recovery key</Link><Link className={buttonClass()} to="/workspace">Your events</Link></>}>
          Open it in the browser that created it, sign in to the account it’s saved in, or take over with the recovery key. If someone just recovered the room, it has moved to their browser.
        </Empty>
      </Shell>
    )
  if (refused === 'EXPIRED')
    return <Missing title="This event can no longer be recovered">Its retention period has ended and its history has been removed.</Missing>
  if (refused) return <Missing title="No room with that code">Check the code. Old rooms are deleted.</Missing>
  if (!value) return <Connecting link={link} />
  const { status, startedAt, phase } = value.room

  if (status === 'suspended')
    return (
      <Shell narrow>
        <Empty title="This room has been suspended" actions={<Link className={buttonClass()} to="/workspace">Your events</Link>}>
          Nothing can be played or changed. Scores and history are kept as they were.
        </Empty>
      </Shell>
    )

  return (
    <HostContext.Provider value={value}>
      {isHost && service.HostExtras && <service.HostExtras room={value.room} />}
      {status === 'finished' ? <Results /> : !startedAt && phase === 'lobby' ? <Lobby /> : <Console />}
    </HostContext.Provider>
  )
}

export function HostPage() {
  const code = normaliseCode(useParams().code ?? '')
  return <HostRoom code={code} actor={HOST} />
}
