/** Where a co-host accepts an invitation and then works. */
import { useEffect, useState } from 'react'
import { useLocation, useParams } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { Button, Notice } from '../../components/ui'
import { describeRejection, rejection } from '../../domain/messages'
import { normaliseCode } from '../../domain/roomCode'
import type { Actor } from '../../domain/types'
import type { Failure } from '../../services/competitionService'
import { request } from '../../services/live/api'
import { HostRoom } from './HostPage'

const COHOST: Actor = { kind: 'moderator', id: 'cohost', name: 'Co-host' }

export function CohostDeskPage() {
  const code = normaliseCode(useParams().code ?? '')
  // Read once, then removed from the address bar, so the token stays out of history and screenshots.
  const [token, setToken] = useState(useLocation().hash.slice(1))
  const [failure, setFailure] = useState<Failure | null>(null)
  const [busy, setBusy] = useState(false)
  useTitle('Co-host')
  useEffect(() => {
    if (location.hash) history.replaceState(history.state, '', location.pathname)
  }, [])

  if (!token) return <HostRoom code={code} actor={COHOST} role="cohost" />
  return (
    <Shell narrow>
      <div className="stack">
        <h1>Help run room <span className="code">{code}</span></h1>
        <p>The host has asked you to help. What you can do depends on the role they chose, and they can change it at any time.</p>
        {failure && <Notice tone="stop" role="alert" title={rejection(failure.code).title}>{describeRejection(failure.code, failure.detail)}</Notice>}
        <div>
          <Button
            variant="go"
            size="lg"
            disabled={busy}
            onClick={async () => {
              setBusy(true)
              const result = await request('POST', `/rooms/${code}/cohost-sessions`, { token })
              setBusy(false)
              if (result.ok) setToken('')
              else setFailure(result)
            }}
          >
            {busy ? 'Opening…' : 'Accept and open the desk'}
          </Button>
        </div>
        <p className="small muted">Only accept if you know the host. The link works once, in this browser.</p>
      </div>
    </Shell>
  )
}
