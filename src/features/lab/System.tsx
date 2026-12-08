import { Brand, Button, Check, Field, Key, SignalBar, StandingsList, Status } from '../../components/ui'
import { standings } from '../../domain/selectors'
import { Buzzer } from '../play/Buzzer'
import type { BuzzerFace } from '../play/participantView'
import '../host/host.css'
import { scored } from './fixtures'

const COLOURS: [string, string][] = [
  ['paper', 'Page'], ['paper-raised', 'Panels, inputs'], ['paper-sunk', 'Recessed'], ['rule', 'Hairlines'], ['ink', 'Text, primary'], ['ink-3', 'Secondary text'],
  ['desk', 'Phone, projector'], ['desk-3', 'Unlit lamp'], ['go', 'Open, correct'], ['hold', 'Held, pending'], ['stop', 'Closed, error, destructive'], ['focus', 'Focus ring only'],
]

const FACES: BuzzerFace[] = ['idle', 'live', 'sending', 'mine', 'right', 'locked', 'nolink']

export function System() {
  return (
    <>
      <section className="section">
        <h2>Mark and wordmark</h2>
        <div className="row row--wrap" style={{ gap: 48 }}>
          <Brand to={null} size={48} />
          <Brand to={null} size={20} />
          <img src="/favicon.svg" width={48} height={48} alt="Favicon: a lit dome on its base" />
        </div>
        <p className="muted">A lamp dome on a base with three rays: a buzzer and a signal light in one shape.</p>
      </section>

      <section className="section">
        <h2>Colour</h2>
        <ul className="lab__swatches">
          {COLOURS.map(([token, role]) => (
            <li key={token}>
              <i style={{ background: `var(--${token})` }} />
              <code>--{token}</code>
              <span className="muted">{role}</span>
            </li>
          ))}
        </ul>
      </section>

      <section className="section">
        <h2>Type</h2>
        <p style={{ fontSize: 56, fontWeight: 900, fontStretch: '70%', lineHeight: 1 }}>Archivo condensed: scores 1234567890</p>
        <p style={{ fontSize: 32, fontWeight: 800, fontStretch: '85%' }}>Archivo: headlines and states</p>
        <p style={{ fontSize: 15 }}>Archivo regular for interface text. Short, concrete sentences.</p>
        <p className="code" style={{ fontSize: 28 }}>IBM PLEX MONO · QUEST · 0:15</p>
        <p className="small muted">Scale (px): 12, 13, 15, 18, 24, 34, 48, then fluid display sizes. Numbers use tabular figures so layouts don’t jump.</p>
      </section>

      <section className="section">
        <h2>Space, shape, depth, motion</h2>
        <div className="table-wrap">
          <table className="table">
            <tbody>
              <tr><td>Spacing</td><td>4, 8, 12, 16, 24, 32, 48, 64 px</td></tr>
              <tr><td>Corner radius</td><td>3 (tags), 6 (controls), 10 (dialogs). Only the buzzer is round.</td></tr>
              <tr><td>Borders</td><td>1 px rule between rows, 1.5 px ink for controls and section heads, 2 px for keys</td></tr>
              <tr><td>Depth</td><td>Solid offset under physical controls (keys 4 px, buzzer 8 px). One soft shadow, for dialogs.</td></tr>
              <tr><td>Motion</td><td>90 ms press, 160 ms state, 420 ms winner reveal. None under reduced-motion.</td></tr>
              <tr><td>Focus</td><td>3 px blue outline, offset 2 px</td></tr>
            </tbody>
          </table>
        </div>
      </section>

      <section className="section">
        <h2>Signal bar</h2>
        <div className="stack">
          {(['off', 'go', 'hold', 'stop', 'ink'] as const).map((tone) => (
            <div key={tone} className="row">
              <code style={{ width: 48 }}>{tone}</code>
              <div className="grow"><SignalBar tone={tone} /></div>
            </div>
          ))}
          <div className="row">
            <code style={{ width: 48 }}>40%</code>
            <div className="grow"><SignalBar tone="go" progress={0.4} /></div>
          </div>
        </div>
      </section>

      <section className="section">
        <h2>Controls</h2>
        <div className="row row--wrap">
          <Button variant="go">Go</Button>
          <Button variant="primary">Primary</Button>
          <Button>Default</Button>
          <Button variant="danger">Destructive</Button>
          <Button variant="quiet">Quiet</Button>
          <Button disabled>Disabled</Button>
        </div>
        <div className="row row--wrap" style={{ marginTop: 16, gap: 12 }}>
          <Key lead tone="go" label="Open buzzer" hint="A" />
          <Key tone="stop" icon="cross" label="Incorrect" detail="−5 points" hint="X" />
          <Key tone="ink" label="Close" hint="A" />
          <Key label="Disabled" disabled />
        </div>
        <div className="lab__errors" style={{ marginTop: 16 }}>
          <Field label="Field" hint="Hint before the input.">{(p) => <input {...p} className="input" defaultValue="Kept after an error" />}</Field>
          <Field label="Field with an error" error="Say what is wrong and how to fix it.">{(p) => <input {...p} className="input" />}</Field>
          <Check label="Option" hint="With its consequence." checked onChange={() => {}} />
        </div>
      </section>

      <section className="section">
        <h2>Buzzer faces</h2>
        <div className="lab__buzzers on-desk">
          {FACES.map((face) => (
            <figure key={face}>
              <Buzzer face={face} label={{ idle: 'Wait', live: 'Buzz', sending: 'Sending', mine: 'You', right: 'Correct', locked: 'Locked', nolink: 'No link' }[face]} size="150px" />
              <figcaption>{face}</figcaption>
            </figure>
          ))}
        </div>
      </section>

      <section className="section">
        <h2>Status and standings</h2>
        <div className="row row--wrap" style={{ gap: 20 }}>
          <Status tone="ok">Connected</Status>
          <Status tone="ready">Ready</Status>
          <Status tone="warn">Reconnecting</Status>
          <Status tone="bad">Disconnected</Status>
          <Status tone="wait">Awaiting approval</Status>
        </div>
        <div style={{ maxWidth: 360, marginTop: 16 }}>
          <StandingsList rows={standings(scored())} limit={5} cut={3} />
        </div>
      </section>
    </>
  )
}
