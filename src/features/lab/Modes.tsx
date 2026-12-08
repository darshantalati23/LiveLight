/**
 * Secondary modes, explored but not connected to rooms. Rapid-fire and reaction
 * run locally so their rhythm can be judged.
 */
import { useEffect, useRef, useState } from 'react'
import { Button, Key, SignalBar } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { formatClock } from '../../domain/selectors'
import '../host/host.css'

type Mark = 'correct' | 'incorrect' | 'pass'
const LENGTH = 60_000

function RapidFire() {
  const [remaining, setRemaining] = useState(LENGTH)
  const [running, setRunning] = useState(false)
  const [marks, setMarks] = useState<Mark[]>([])

  useEffect(() => {
    if (!running) return
    let last = performance.now()
    const t = setInterval(() => {
      const now = performance.now()
      const elapsed = now - last
      last = now
      setRemaining((r) => Math.max(0, r - elapsed))
    }, 100)
    return () => clearInterval(t)
  }, [running])

  useEffect(() => {
    if (remaining === 0) setRunning(false)
  }, [remaining])

  const count = (m: Mark) => marks.filter((x) => x === m).length
  const over = remaining === 0

  return (
    <div className="rapid">
      <SignalBar tone={over ? 'stop' : running ? 'go' : 'off'} progress={over ? 1 : remaining / LENGTH} segments={30} height={16} />
      <p className="eyebrow">Rapid fire · Team Kites · {over ? 'Time' : running ? 'Running' : remaining === LENGTH ? 'Ready' : 'Held'}</p>
      <p className="rapid__clock num" role="timer">{formatClock(remaining)}</p>
      <dl className="rapid__tally">
        <div><dt>Correct</dt><dd>{count('correct')}</dd></div>
        <div><dt>Incorrect</dt><dd>{count('incorrect')}</dd></div>
        <div><dt>Passed</dt><dd>{count('pass')}</dd></div>
        <div><dt>Score</dt><dd>{count('correct') * 10 - count('incorrect') * 5}</dd></div>
      </dl>
      <div className="rapid__keys">
        <Key tone="go" icon="check" label="Correct" disabled={!running} onClick={() => setMarks([...marks, 'correct'])} />
        <Key tone="stop" icon="cross" label="Incorrect" disabled={!running} onClick={() => setMarks([...marks, 'incorrect'])} />
        <Key icon="next" label="Pass" disabled={!running} onClick={() => setMarks([...marks, 'pass'])} />
      </div>
      <div className="row row--wrap">
        <Button variant="primary" disabled={over} onClick={() => setRunning(!running)}>{running ? 'Hold' : remaining === LENGTH ? 'Start 60 s' : 'Resume'}</Button>
        <Button disabled={!marks.length} onClick={() => setMarks(marks.slice(0, -1))}>Take back last mark</Button>
        <Button variant="quiet" onClick={() => { setRunning(false); setRemaining(LENGTH); setMarks([]) }}>End and reset</Button>
      </div>
    </div>
  )
}

type Reaction = 'idle' | 'waiting' | 'signal' | 'false' | 'result'

const REACTION: Record<Reaction, { title: string; note: string; tone: Tone }> = {
  idle: { title: 'Reaction challenge', note: 'Tap to arm. Then wait for the signal.', tone: 'off' },
  waiting: { title: 'Wait…', note: 'Do not tap yet. The signal comes at an unpredictable moment.', tone: 'hold' },
  signal: { title: 'NOW', note: 'Tap!', tone: 'go' },
  false: { title: 'False start', note: 'You tapped before the signal. This attempt doesn’t count.', tone: 'stop' },
  result: { title: '', note: 'Observed response time, including screen and network delay. Not a verified reaction time.', tone: 'ink' },
}

function ReactionChallenge() {
  const [state, setState] = useState<Reaction>('idle')
  const [ms, setMs] = useState(0)
  const shownAt = useRef(0)
  useEffect(() => {
    if (state !== 'waiting') return
    const t = setTimeout(() => {
      shownAt.current = performance.now()
      setState('signal')
    }, 1500 + Math.random() * 3000)
    return () => clearTimeout(t)
  }, [state])

  const tap = () => {
    if (state === 'waiting') return setState('false')
    if (state === 'signal') {
      setMs(Math.round(performance.now() - shownAt.current))
      return setState('result')
    }
    setState('waiting')
  }
  const copy = REACTION[state]
  return (
    <button type="button" className="react" data-state={state} onPointerDown={(e) => e.button === 0 && tap()} onClick={(e) => e.detail === 0 && tap()}>
      <SignalBar tone={copy.tone} segments={16} />
      <span className="react__title" role="status">{state === 'result' ? `${ms} ms` : copy.title}</span>
      <span>{copy.note}</span>
      {(state === 'false' || state === 'result') && <span className="react__again">Tap to try again</span>}
    </button>
  )
}

const FUTURE = [
  { name: 'Multiple choice', body: 'The host reveals four lettered keys on phones. The projector shows how many have answered, never what, until the reveal. Scoring reuses the append-only history.', sketch: ['A', 'B', 'C', 'D'] },
  { name: 'Audience poll', body: 'Spectators vote once per prompt from the watch view. Results are shown as ranked bars on the projector and never change competition scores.', sketch: ['62%', '23%', '15%'] },
  { name: 'Knockout', body: 'Stages with a cut line. Eliminated contestants move to the spectator view. Brackets are generated only when the host asks.', sketch: ['8', '4', '2', '1'] },
]

export function Modes() {
  return (
    <>
      <p className="lab__lede">Concepts for later releases. They share the signal bar, keys and score record, and are deliberately absent from the product’s navigation.</p>
      <section className="section">
        <h2>Rapid fire</h2>
        <RapidFire />
      </section>
      <section className="section">
        <h2>Reaction challenge</h2>
        <ReactionChallenge />
        <p className="small muted" style={{ marginTop: 8 }}>States: waiting, active signal, false start, result.</p>
      </section>
      <section className="section">
        <h2>Later</h2>
        <div className="table-wrap">
          <table className="table">
            <tbody>
              {FUTURE.map((f) => (
                <tr key={f.name}>
                  <td><strong>{f.name}</strong></td>
                  <td>{f.body}</td>
                  <td><span className="row">{f.sketch.map((s) => <span key={s} className="tag">{s}</span>)}</span></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
    </>
  )
}
