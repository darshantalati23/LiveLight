import { Link, useNavigate } from 'react-router'
import { buttonClass, SignalBar } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { Shell, useTitle } from '../../app/Shell'
import { isDemo } from '../../services/mode'
import { CodeForm } from '../join/CodeForm'
import { PracticeBuzzer } from './PracticeBuzzer'
import './home.css'

const STEPS: { tone: Tone; progress: number; title: string; text: string }[] = [
  { tone: 'off', progress: 0, title: 'People join', text: 'They scan the code or type it. No app, no account.' },
  { tone: 'go', progress: 1, title: 'You open the buzzer', text: 'Ask your question however you like: aloud, on slides, on a whiteboard.' },
  { tone: 'hold', progress: 1, title: 'One name lights up', text: 'The server picks who was first. You judge the answer and the score follows.' },
]

export function HomePage() {
  const navigate = useNavigate()
  useTitle('')
  return (
    <Shell className="home">
      <div className="home__top">
        <div className="home__entry">
          <h1>Turn your phone into a buzzer.</h1>
          <p className="home__lede">LiveLight runs the buzzers and the scoreboard for quizzes, class games and competitions. You bring the questions.</p>

          <section className="home__join" aria-labelledby="join-heading">
            <h2 id="join-heading" className="sr-only">Join an event</h2>
            <CodeForm onSubmit={(code) => navigate(`/join/${code}`)} />
          </section>

          <section className="home__host" aria-labelledby="host-heading">
            <div>
              <h2 id="host-heading">Running the event?</h2>
              <p className="muted small">A basic room takes a name and one click.</p>
            </div>
            <Link className={buttonClass({ variant: 'go', size: 'lg' })} to="/create">Create a competition</Link>
          </section>

          <p className="small home__returning">
            Hosted before? <Link to="/workspace">Your events</Link> · <Link to="/recover">Recover an event</Link>
          </p>
        </div>

        <PracticeBuzzer />
      </div>

      <section className="home__how" aria-labelledby="how-heading">
        <h2 id="how-heading">How a question runs</h2>
        <ol>
          {STEPS.map((s) => (
            <li key={s.title}>
              <SignalBar tone={s.tone} progress={s.progress} segments={10} />
              <h3>{s.title}</h3>
              <p className="muted">{s.text}</p>
            </li>
          ))}
        </ol>
      </section>

      {!isDemo && <footer className="home__foot small muted"><p><Link to="/privacy">What LiveLight keeps about you</Link></p></footer>}
      {isDemo && <footer className="home__foot small muted">
        <p>
          Demonstration: events live in this browser only. Demo room <Link to="/join/QUEST"><span className="code">QUEST</span></Link>, or{' '}
          <Link to="/host/QUEST">host it</Link>.
        </p>
        <p><Link to="/design">Design notes and screen gallery</Link></p>
      </footer>}
    </Shell>
  )
}

export function PracticePage() {
  useTitle('Practice')
  return (
    <Shell narrow>
      <h1 className="sr-only">Practice buzzer</h1>
      <PracticeBuzzer />
      <p className="small muted" style={{ marginTop: 16 }}>
        This practice runs only on this device. Nothing is sent, and timings include your screen’s own delay.
      </p>
    </Shell>
  )
}
