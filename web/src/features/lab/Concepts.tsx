import type { ComponentType } from 'react'
import { Scaled } from '../../components/Scaled'
import {
  RackDisplay, RackHome, RackHost, RackPhone,
  SheetDisplay, SheetHome, SheetHost, SheetPhone,
  ShowDisplay, ShowHome, ShowHost, ShowPhone,
} from './ConceptScreens'

const CONCEPTS: { id: string; name: string; idea: string; type: string; screens: ComponentType[] }[] = [
  {
    id: 'A',
    name: 'Rack',
    idea: 'Broadcast and timing equipment: dense, dark, labelled keys with lamps, contestants as channel strips.',
    type: 'IBM Plex Sans and Plex Mono',
    screens: [RackHome, RackHost, RackPhone, RackDisplay],
  },
  {
    id: 'B',
    name: 'Showtime',
    idea: 'A tactile game show: podiums instead of tables, a dome buzzer, marquee bulbs, loud colour.',
    type: 'Bricolage Grotesque',
    screens: [ShowHome, ShowHost, ShowPhone, ShowDisplay],
  },
  {
    id: 'C',
    name: 'Scoresheet',
    idea: 'The quizmaster’s paper sheet: typography and rules, a question-by-question ledger, actions as text.',
    type: 'Newsreader and Instrument Sans',
    screens: [SheetHome, SheetHost, SheetPhone, SheetDisplay],
  },
]

const FRAMES = [
  { label: 'Homepage', w: 1280, h: 800 },
  { label: 'Host control', w: 1280, h: 800 },
  { label: 'Player phone', w: 390, h: 780 },
  { label: 'Public display', w: 1280, h: 720 },
]

const VERDICT: [string, string, string, string][] = [
  ['Practical usability', 'Fast for trained operators; the wall of equal keys hides the next step from a teacher.', 'Obvious and friendly; podiums stop working past six teams.', 'Calm and readable; text-link actions are too easy to miss under pressure.'],
  ['Distinctiveness', 'Strong, though “dark console” is a crowded look.', 'Strong, but close to every party-game app.', 'Strongest departure; reads as publication more than instrument.'],
  ['Design system at scale', 'Handles dense admin and 200 players well.', 'Every new screen needs new set dressing.', 'Tables scale well; live states have little vocabulary.'],
  ['Accessibility', 'Small mono capitals and colour-coded lamps are weak points.', 'Glows and white on orange lose contrast.', 'High contrast; state change relies heavily on words.'],
  ['Live competition', 'Excellent state signalling.', 'Best audience energy and best buzzer.', 'Best score record, weakest urgency.'],
]

export function Concepts() {
  return (
    <>
      <p className="lab__lede">Three directions were drawn before building. They differ in layout, type and temperament, not only colour. These are static pictures.</p>
      {CONCEPTS.map((c) => (
        <section key={c.id} className="section">
          <h2>
            {c.id} · {c.name}
          </h2>
          <p>
            {c.idea} <span className="muted">{c.type}.</span>
          </p>
          <div className="lab__concept">
            {c.screens.map((Screen, i) => (
              <figure key={FRAMES[i].label} data-phone={FRAMES[i].w < 500 || undefined}>
                <Scaled width={FRAMES[i].w} height={FRAMES[i].h} label={`Concept ${c.id} ${FRAMES[i].label}`} className="lab__frame">
                  <Screen />
                </Scaled>
                <figcaption>{FRAMES[i].label}</figcaption>
              </figure>
            ))}
          </div>
        </section>
      ))}

      <section className="section">
        <h2>Comparison</h2>
        <p className="small muted">A designer’s judgement against the brief. No user testing was run.</p>
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr><th>Criterion</th><th>A · Rack</th><th>B · Showtime</th><th>C · Scoresheet</th></tr>
            </thead>
            <tbody>
              {VERDICT.map(([criterion, ...cells]) => (
                <tr key={criterion}>
                  <td><strong>{criterion}</strong></td>
                  {cells.map((cell) => <td key={cell}>{cell}</td>)}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>

      <section className="section">
        <h2>Chosen: Signal Desk</h2>
        <ul className="lab__bullets">
          <li><strong>From Rack:</strong> a desk that changes with the competition state, and keys that carry their keyboard shortcut. Without the wall of equal buttons.</li>
          <li><strong>From Showtime:</strong> one tactile object, the buzzer, and a theatrical projector. The rest of the product stays quiet.</li>
          <li><strong>From Scoresheet:</strong> paper background, ruled ranked tables and an append-only score record.</li>
          <li><strong>Binding them:</strong> the signal bar, a row of lamps that shows state, drains as the countdown, and appears on every screen.</li>
        </ul>
      </section>
    </>
  )
}
