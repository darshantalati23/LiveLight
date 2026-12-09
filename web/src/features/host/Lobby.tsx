import { useState } from 'react'
import { Link } from 'react-router'
import { useToast } from '../../components/Toasts'
import { Brand, Button, buttonClass, Check, CopyButton, joinUrl, Notice, Qr, Segmented } from '../../components/ui'
import { rejection } from '../../domain/messages'
import { activeParticipants, isTeamEvent, MODE_LABEL } from '../../domain/selectors'
import { service } from '../../services/hooks'
import { request, useAccount } from '../../services/live/api'
import { CrewPanel } from './CrewPanel'
import { useHost } from './context'
import { SlowNotice, StagesPanel } from './panels'
import { isDemo } from '../../services/mode'
import { JoinDialog } from './JoinInfo'
import { PeopleTable, ReadinessLine, TeamsManager } from './People'

function RecoveryKey() {
  const { room } = useHost()
  const toast = useToast()
  const [key, setKey] = useState(room.recoveryKey)
  const [busy, setBusy] = useState(false)
  const replace = async () => {
    setBusy(true)
    const result = await service.replaceRecoveryKey!(room.code)
    setBusy(false)
    if (result.ok) setKey(result.recoveryKey)
    else toast({ tone: 'stop', title: rejection(result.code).title, text: rejection(result.code).next })
  }
  return (
    <details className="lobby__recovery" open={!!service.replaceRecoveryKey && !!key}>
      <summary>Recovery key</summary>
      {key ? (
        <>
          <p className="small muted">
            Write this down. It’s the only way back into this room from another browser.
            {service.replaceRecoveryKey && ' It disappears when you leave this page.'}
          </p>
          <div className="row row--wrap">
            <span className="code">{key}</span>
            <CopyButton text={key} label="Copy" />
          </div>
        </>
      ) : (
        <p className="small muted">The key was shown when you created the room. Lost it? Make a new one; the old one stops working.</p>
      )}
      {service.replaceRecoveryKey && !key && (
        <Button size="sm" disabled={busy} onClick={() => void replace()}>{busy ? 'Making a key…' : 'Make a new key'}</Button>
      )}
    </details>
  )
}

/** Moves a guest room into the signed-in account, which can then open it from anywhere. */
export function SaveToAccount() {
  const { room } = useHost()
  const account = useAccount()
  const toast = useToast()
  const [busy, setBusy] = useState(false)
  if (room.owned) return <p className="small muted">Saved to an account. Its owner can open it from any device.</p>
  if (!account?.me) return <p className="small muted"><Link to="/account">Sign in</Link> to keep this event in an account.</p>
  return (
    <div>
      <Button
        size="sm"
        disabled={busy}
        onClick={async () => {
          setBusy(true)
          const result = await request('POST', `/rooms/${room.code}/owner`)
          setBusy(false)
          if (result.ok) toast({ tone: 'go', title: 'Saved to your account' })
          else toast({ tone: 'stop', title: result.detail ?? rejection(result.code).title, text: rejection(result.code).next })
        }}
      >
        Save to my account
      </Button>
    </div>
  )
}

export function Lobby() {
  const { room, send, can, isHost, link, degraded } = useHost()
  const [tab, setTab] = useState<'people' | 'teams' | 'stages' | 'crew'>('people')
  const [full, setFull] = useState(false)
  const count = activeParticipants(room).length
  const team = isTeamEvent(room)
  const eligible = room.eligibleCount ?? count
  const tabs = [{ value: 'people' as const, label: 'People' }, ...(team ? [{ value: 'teams' as const, label: 'Teams' }] : []),
    ...(!isDemo && can('settings') ? [{ value: 'stages' as const, label: 'Stages' }] : []), ...(!isDemo && isHost ? [{ value: 'crew' as const, label: 'Crew' }] : [])]

  return (
    <div className="lobby">
      <header className="console__bar">
        <Brand size={18} />
        <div className="console__title">
          <strong>{room.config.name}</strong>
          <span className="muted small">Waiting lobby · {MODE_LABEL[room.stages[0].mode]} · {team ? 'Teams' : 'Individuals'}</span>
        </div>
        {can('display') && (
          <a className={buttonClass({ size: 'sm' })} href={`/display/${room.code}`} target="_blank" rel="noreferrer">
            Open big screen
          </a>
        )}
      </header>

      {link === 'online' && degraded && <SlowNotice />}
      {link !== 'online' && (
        <Notice tone="stop" role="alert" title={link === 'offline' ? 'Connection lost' : 'Recovering the room…'}>
          {link === 'offline' ? 'The room keeps its state. Controls resume when you’re back.' : 'Fetching the latest state.'}
        </Notice>
      )}

      <section className="lobby__join" aria-labelledby="join-title">
        <h2 id="join-title" className="eyebrow">Join at {location.host}/join</h2>
        <span className="bigcode">{room.code}</span>
        <Qr code={room.code} size="min(240px, 100%)" />
        <div className="row row--wrap">
          <CopyButton text={room.code} label="Copy code" />
          <CopyButton text={joinUrl(room.code)} label="Copy link" />
          <Button size="sm" icon="expand" onClick={() => setFull(true)}>Full screen</Button>
        </div>
        {room.config.passcode && <p>Passcode: <strong className="code">{room.config.passcode}</strong></p>}
        {can('participants') && (
          <Check
            label="Lock new entries"
            hint={room.locked ? 'Nobody else can join.' : 'Anyone with the code can join.'}
            checked={room.locked}
            onChange={(locked) => void send({ type: 'entries.lock', locked })}
          />
        )}
        {isHost && <RecoveryKey />}
        {isHost && !isDemo && <SaveToAccount />}
      </section>

      <section className="lobby__roster" aria-label="Participants">
        <div className="row row--between row--wrap">
          <ReadinessLine />
          {tabs.length > 1 && <Segmented label="View" value={tab} onChange={setTab} options={tabs} />}
        </div>
        <div className="lobby__scroll">{tab === 'crew' ? <CrewPanel /> : tab === 'stages' ? <StagesPanel onStageEnd={() => {}} /> : tab === 'teams' && team ? <TeamsManager /> : <PeopleTable />}</div>

        {can('rounds') && (
          <footer className="lobby__foot">
            <Button icon="hand" disabled={eligible === 0 || link !== 'online'} onClick={() => void send({ type: 'round.arm', practice: true, stageId: room.activeStageId })}>
              Practice round
            </Button>
            <span className="grow small muted">
              {count === 0 ? 'Start unlocks when someone joins.' : eligible === 0 ? 'Assign an eligible player before you start.' : 'A practice round checks phones without scoring.'}
            </span>
            <Button variant="go" size="lg" icon="play" disabled={eligible === 0 || link !== 'online'} onClick={() => void send({ type: 'event.start' })}>
              Start competition
            </Button>
          </footer>
        )}
        {!can('rounds') && (
          <footer className="lobby__foot">
            <span className="muted">The host starts the competition.</span>
            <Link className={buttonClass({ variant: 'quiet' })} to="/">Leave</Link>
          </footer>
        )}
      </section>
      <JoinDialog open={full} onClose={() => setFull(false)} />
    </div>
  )
}
