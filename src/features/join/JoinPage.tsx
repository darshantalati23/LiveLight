import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { Button, buttonClass, Field, Notice } from '../../components/ui'
import { REJECTIONS } from '../../domain/messages'
import { participantById } from '../../domain/selectors'
import type { RejectionCode } from '../../domain/types'
import { Shell, useTitle } from '../../app/Shell'
import { service, tabId } from '../../services/hooks'
import { normaliseCode } from '../../services/mock/mockService'
import type { RoomPreview } from '../../services/competitionService'
import { CodeForm } from './CodeForm'

export function JoinPage() {
  const code = normaliseCode(useParams().code ?? '')
  const navigate = useNavigate()
  const [preview, setPreview] = useState<RoomPreview | null>(null)
  const [lookupError, setLookupError] = useState<RejectionCode | null>(null)
  const [checking, setChecking] = useState(false)
  const [name, setName] = useState('')
  const [passcode, setPasscode] = useState('')
  const [teamId, setTeamId] = useState('')
  const [error, setError] = useState<RejectionCode | null>(null)
  const [sending, setSending] = useState(false)
  useTitle(preview ? `Join ${preview.name}` : 'Join an event')

  const lookup = useCallback(async () => {
    setPreview(null)
    setLookupError(null)
    if (!code) return
    // Same tab, already joined: go straight back to the buzzer.
    const existing = service.getSnapshot(code)
    const mine = existing && participantById(existing, tabId(code))
    if (mine && mine.status !== 'removed') {
      navigate(`/play/${code}`, { replace: true })
      return
    }
    setChecking(true)
    const result = await service.preview(code)
    setChecking(false)
    if (result.ok) setPreview(result.preview)
    else setLookupError(result.code)
  }, [code, navigate])

  useEffect(() => void lookup(), [lookup])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!preview) return
    if (name.trim().length < 2) return setError('NAME_INVALID')
    setSending(true)
    setError(null)
    const id = tabId(preview.code)
    const result = await service.send(
      preview.code,
      { type: 'join', participantId: id, name, passcode, teamId: teamId || null },
      { kind: 'participant', id, name },
    )
    setSending(false)
    if (result.ok) navigate(`/play/${preview.code}`)
    else setError(result.code)
  }

  const fieldError = (...codes: RejectionCode[]) => (error && codes.includes(error) ? `${REJECTIONS[error].title}. ${REJECTIONS[error].next}` : undefined)
  const formError = error && !['NAME_TAKEN', 'NAME_INVALID', 'BAD_PASSCODE'].includes(error) ? error : null
  const closed = preview && (preview.finished || !preview.entriesOpen)

  return (
    <Shell narrow>
      {!preview && (
        <div className="stack">
          <h1>Join an event</h1>
          {lookupError && (
            <Notice
              tone="stop"
              role="alert"
              title={REJECTIONS[lookupError].title}
              actions={lookupError === 'SERVICE_UNAVAILABLE' ? <Button size="sm" onClick={lookup}>Try again</Button> : undefined}
            >
              {code} · {REJECTIONS[lookupError].next}
            </Notice>
          )}
          <CodeForm key={code} initial={code} busy={checking} autoFocus onSubmit={(next) => (next === code ? void lookup() : navigate(`/join/${next}`))} />
        </div>
      )}

      {preview && (
        <form className="stack" onSubmit={submit} noValidate>
          <div>
            <p className="eyebrow">
              Room <span className="code">{preview.code}</span>
            </p>
            <h1>{preview.name}</h1>
          </div>

          {closed ? (
            <Notice
              tone="hold"
              title={preview.finished ? REJECTIONS.FINISHED.title : REJECTIONS.REGISTRATION_CLOSED.title}
              actions={
                <>
                  {preview.spectators && <Link className={buttonClass({ size: 'sm' })} to={`/watch/${preview.code}`}>Watch as a spectator</Link>}
                  <Link className={buttonClass({ size: 'sm', variant: 'quiet' })} to="/join">Use another code</Link>
                </>
              }
            >
              {preview.finished ? REJECTIONS.FINISHED.next : REJECTIONS.REGISTRATION_CLOSED.next}
            </Notice>
          ) : (
            <>
              {formError && (
                <Notice tone="stop" role="alert" title={REJECTIONS[formError].title}>
                  {REJECTIONS[formError].next}
                </Notice>
              )}
              <Field label="Your name" hint="Shown to the host and on the big screen." error={fieldError('NAME_TAKEN', 'NAME_INVALID')}>
                {(p) => <input {...p} className="input" value={name} maxLength={24} autoComplete="nickname" autoFocus onChange={(e) => setName(e.target.value)} />}
              </Field>
              {preview.needsPasscode && (
                <Field label="Room passcode" hint="Your host will have it." error={fieldError('BAD_PASSCODE')}>
                  {(p) => <input {...p} className="input" value={passcode} autoCapitalize="none" autoComplete="off" onChange={(e) => setPasscode(e.target.value)} />}
                </Field>
              )}
              {preview.participation === 'team' &&
                (preview.selfSelectTeams ? (
                  <Field label="Team">
                    {(p) => (
                      <select {...p} className="select" value={teamId} onChange={(e) => setTeamId(e.target.value)}>
                        <option value="">Let the host choose</option>
                        {preview.teams.map((t) => (
                          <option key={t.id} value={t.id}>{t.name}</option>
                        ))}
                      </select>
                    )}
                  </Field>
                ) : (
                  <p className="muted">This is a team event. Your host will put you in a team.</p>
                ))}
              <Button type="submit" variant="go" size="lg" block disabled={sending}>
                {sending ? 'Joining…' : 'Join event'}
              </Button>
              <p className="small muted">No account needed. <Link to="/join">Wrong room?</Link></p>
            </>
          )}
        </form>
      )}
    </Shell>
  )
}
