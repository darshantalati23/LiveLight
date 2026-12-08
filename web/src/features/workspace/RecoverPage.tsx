import { useState } from 'react'
import type { FormEvent } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { Button, Field, Notice } from '../../components/ui'
import { describeRejection, rejection } from '../../domain/messages'
import { normaliseCode } from '../../domain/roomCode'
import type { RejectionCode } from '../../domain/types'
import { service } from '../../services/hooks'
import { isDemo } from '../../services/mode'

export function RecoverPage() {
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const [code, setCode] = useState(normaliseCode(params.get('code') ?? ''))
  const [key, setKey] = useState('')
  const [failure, setFailure] = useState<RejectionCode | null>(null)
  const [busy, setBusy] = useState(false)
  useTitle('Recover an event')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    const result = await service.recover(code, key)
    setBusy(false)
    if (result.ok) navigate(`/host/${code}`)
    else setFailure(result.code)
  }

  return (
    <Shell narrow>
      <form className="stack" onSubmit={submit} noValidate>
        <h1>Recover an event</h1>
        <p className="muted">You need the room code and the recovery key shown in the waiting lobby.{!isDemo && ' The browser hosting it now will be signed out.'}</p>
        {failure && failure !== 'NOT_FOUND' && failure !== 'BAD_RECOVERY_KEY' && (
          <Notice tone="stop" role="alert" title={rejection(failure).title}>
            {rejection(failure).next}
          </Notice>
        )}
        <Field label="Room code" error={failure === 'NOT_FOUND' ? 'No event uses that code. Check it, or it may have been deleted.' : undefined}>
          {(p) => <input {...p} className="input code" value={code} autoCapitalize="characters" onChange={(e) => { setFailure(null); setCode(normaliseCode(e.target.value)) }} />}
        </Field>
        <Field label="Recovery key" error={failure === 'BAD_RECOVERY_KEY' ? describeRejection(failure) : undefined}>
          {(p) => <input {...p} className="input code" value={key} maxLength={40} autoComplete="off" placeholder={isDemo ? 'XXXX-XXXX-XXXX' : 'XXXX-XXXX-XXXX-XXXX'} onChange={(e) => { setFailure(null); setKey(e.target.value.toUpperCase()) }} />}
        </Field>
        <Button type="submit" variant="primary" size="lg" disabled={busy || code.length < 5 || !key}>
          {busy ? 'Checking…' : 'Recover event'}
        </Button>
        {isDemo && <p className="small muted">Demonstration: events exist only in the browser that created them. The expired demo room is PAST7.</p>}
      </form>
    </Shell>
  )
}
