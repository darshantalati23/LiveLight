/**
 * DEVELOPMENT ONLY. Registered solely when import.meta.env.DEV, so it is not in
 * a production build. Open it in its own tab to disturb the other tabs.
 */
import { useState, useSyncExternalStore } from 'react'
import { useTitle } from '../../app/Shell'
import { Brand, Button, buttonClass, Check, Notice, ParticipantStatusLabel, Segmented } from '../../components/ui'
import { REJECTIONS } from '../../domain/messages'
import type { Command, Participant } from '../../domain/types'
import { useEvents } from '../../services/mock/hooks'
import { clearAll, getFaults, setFaults, subscribe } from '../../services/mock/store'
import { mockService, seedIfEmpty } from '../../services/mock/mockService'

export function ScenarioPage() {
  const faults = useSyncExternalStore(subscribe, getFaults)
  const events = useEvents().filter((r) => r.status !== 'expired')
  const [chosen, setChosen] = useState('')
  const [note, setNote] = useState('')
  const room = events.find((r) => r.code === chosen) ?? events.find((r) => !r.sample) ?? events.find((r) => r.code === 'QUEST')
  useTitle('Scenarios (development)')

  const act = async (command: Command) => {
    if (!room) return
    const result = await mockService.send(room.code, command, { kind: 'host', id: 'host', name: 'Host' })
    setNote(result.ok ? 'Done.' : `Refused: ${result.detail ?? REJECTIONS[result.code].title}`)
  }

  const system = (command: Command) => room && mockService.send(room.code, command, { kind: 'system', id: 'demo-sys', name: 'System' })

  const toggleLink = async (p: Participant) => {
    const dropped = faults.offline.includes(p.id) || p.connection !== 'connected'
    if (p.demo) {
      await system({ type: 'presence', participantId: p.id, connection: dropped ? 'reconnecting' : 'disconnected' })
      if (dropped) setTimeout(() => void system({ type: 'presence', participantId: p.id, connection: 'connected' }), 2000)
    } else if (dropped) {
      setFaults({ offline: faults.offline.filter((id) => id !== p.id) })
    } else {
      await system({ type: 'presence', participantId: p.id, connection: 'disconnected' })
      setFaults({ offline: [...faults.offline, p.id] })
    }
  }

  return (
    <main className="page" style={{ maxWidth: 860 }}>
      <Brand size={18} />
      <h1 style={{ marginTop: 12 }}>Scenario selector</h1>
      <Notice tone="hold" title="Development tool, local simulation">
        These controls fake failures in the mock service shared by tabs of this browser.
      </Notice>

      <section className="section">
        <h2>Room</h2>
        <select className="select" aria-label="Room" value={room?.code ?? ''} onChange={(e) => setChosen(e.target.value)}>
          {events.map((r) => (
            <option key={r.code} value={r.code}>{r.code} · {r.config.name} · {r.status === 'finished' ? 'finished' : r.phase}</option>
          ))}
        </select>
        {room && (
          <div className="row row--wrap" style={{ marginTop: 8 }}>
            {([['host', 'Host'], ['join', 'New player'], ['display', 'Projector'], ['watch', 'Spectator']] as const).map(([path, label]) => (
              <a key={path} className={buttonClass({ size: 'sm' })} href={`/${path}/${room.code}`} target="_blank" rel="noreferrer">{label} tab</a>
            ))}
          </div>
        )}
      </section>

      <section className="section stack">
        <h2>Network and service</h2>
        <div className="row row--wrap">
          <span>Round-trip delay</span>
          <Segmented label="Delay" value={String(faults.latencyMs)} onChange={(v) => setFaults({ latencyMs: Number(v) })} options={[{ value: '220', label: '0.2 s' }, { value: '1500', label: '1.5 s' }, { value: '4000', label: '4 s' }]} />
        </div>
        <Check label="Service unavailable" checked={faults.serviceDown} onChange={(serviceDown) => setFaults({ serviceDown })} />
        <Check
          label="Host connection interrupted"
          hint="Affects the room chosen above, and its players."
          checked={faults.hostOffline}
          onChange={(hostOffline) => {
            setFaults({ hostOffline })
            void system({ type: 'host.presence', away: hostOffline })
          }}
        />
        <Check label="Event history unavailable" checked={faults.historyUnavailable} onChange={(historyUnavailable) => setFaults({ historyUnavailable })} />
      </section>

      <section className="section stack">
        <h2>One-time faults</h2>
        <Check label="Reject the next real player’s buzz" hint="Server says the buzzer had closed." checked={faults.rejectNextBuzz} onChange={(rejectNextBuzz) => setFaults({ rejectNextBuzz })} />
        <Check label="A co-host judges first on the host’s next judgement" hint="Shows duplicate-score protection." checked={faults.conflictNextJudge} onChange={(conflictNextJudge) => setFaults({ conflictNextJudge })} />
      </section>

      <section className="section stack">
        <h2>Demo players</h2>
        <Check label="Join new lobbies automatically" checked={faults.demoJoin} onChange={(demoJoin) => setFaults({ demoJoin })} />
        <div className="row row--wrap">
          <span>Buzzing</span>
          <Segmented label="Demo buzzing" value={faults.demoBuzz} onChange={(demoBuzz) => setFaults({ demoBuzz })} options={[{ value: 'off', label: 'Off' }, { value: 'normal', label: 'After ~3 s' }, { value: 'fast', label: 'Almost at once' }]} />
        </div>
      </section>

      {room && (
        <section className="section">
          <h2>Players in {room.code}</h2>
          <div className="row row--wrap" style={{ marginBottom: 12 }}>
            <Button size="sm" onClick={() => void act({ type: 'event.pause', paused: !room.paused })}>{room.paused ? 'Resume' : 'Pause'} event</Button>
            <Button size="sm" onClick={() => void act({ type: 'entries.lock', locked: !room.locked })}>{room.locked ? 'Unlock' : 'Lock'} entries</Button>
            <span className="small muted" role="status">{note}</span>
          </div>
          <table className="table">
            <tbody>
              {room.participants.filter((p) => p.status !== 'removed').map((p) => (
                <tr key={p.id}>
                  <td>{p.name} {p.demo && <span className="tag">demo</span>}</td>
                  <td><ParticipantStatusLabel participant={p} /></td>
                  <td className="r">
                    <Button size="sm" onClick={() => void toggleLink(p)}>{p.connection === 'connected' && !faults.offline.includes(p.id) ? 'Drop connection' : 'Restore'}</Button>{' '}
                    <Button size="sm" variant="danger" onClick={() => void act({ type: 'participant.status', ids: [p.id], status: 'removed' })}>Remove</Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {room.participants.length === 0 && <p className="muted">No players yet.</p>}
        </section>
      )}

      <section className="section">
        <h2>Reset</h2>
        <Button
          variant="danger"
          onClick={() => {
            if (!confirm('Delete every room in this browser and restore the demo data?')) return
            clearAll()
            seedIfEmpty()
            setNote('Demo data restored.')
          }}
        >
          Delete all local rooms and restore demo data
        </Button>
        <p className="small muted" style={{ marginTop: 8 }}>
          Seeded codes: QUEST (open), PASS7 (passcode “tiger”), FULL7 (full), SHUT7 (entries closed), PAST7 (expired).
        </p>
      </section>
    </main>
  )
}
