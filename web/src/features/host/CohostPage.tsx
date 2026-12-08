/** Co-host invitations exist only in the demonstration. The real server has no such role yet. */
import { useMemo } from 'react'
import { useParams } from 'react-router'
import { Missing, useTitle } from '../../app/Shell'
import { useToast } from '../../components/Toasts'
import { Brand, Button } from '../../components/ui'
import { rejection } from '../../domain/messages'
import { normaliseCode } from '../../domain/roomCode'
import type { Actor } from '../../domain/types'
import { useRoomSnapshot } from '../../services/mock/hooks'
import { mockService } from '../../services/mock/mockService'
import { HostRoom } from './HostPage'
import { PERMISSION_LABEL, ROLE_LABEL } from './panels'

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
              const result = await mockService.send(code, { type: 'organizer.accept', token: organizer.token }, { kind: 'participant', id: organizer.id, name: organizer.name })
              if (!result.ok) toast({ tone: 'stop', title: result.detail ?? rejection(result.code).title, text: rejection(result.code).next })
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
