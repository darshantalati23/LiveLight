import { Link, NavLink, useParams } from 'react-router'
import { useTitle } from '../../app/Shell'
import { Brand } from '../../components/ui'
import { Concepts } from './Concepts'
import { Modes } from './Modes'
import { States } from './States'
import { System } from './System'
import { Wireframes } from './Wireframes'
import './lab.css'

const SECTIONS = {
  concepts: ['Directions', Concepts],
  wireframes: ['Wireframes', Wireframes],
  system: ['Design system', System],
  states: ['States gallery', States],
  modes: ['Future modes', Modes],
} as const

const ROUTES: [string, string, string][] = [
  ['/', 'Homepage', 'Public'],
  ['/create', 'Event creation', 'Host'],
  ['/host/QUEST', 'Waiting lobby, then control centre', 'Host'],
  ['/join/QUEST', 'Join and play', 'Participant'],
  ['/display/QUEST', 'Projector', 'Audience'],
  ['/watch/QUEST', 'Spectator', 'Audience'],
  ['/workspace', 'Event history and templates', 'Registered host'],
  ['/reports/KT9MX', 'Report', 'Host'],
  ['/replay/KT9MX', 'Replay', 'Host'],
  ['/admin', 'Platform console', 'Administrator'],
]

export function LabPage() {
  const key = useParams().section as keyof typeof SECTIONS | undefined
  const entry = key ? SECTIONS[key] : undefined
  const Section = entry?.[1]
  useTitle(entry ? entry[0] : 'Design notes')
  return (
    <>
      <header className="topbar">
        <Brand size={20} />
        <nav aria-label="Design notes">
          <NavLink to="/design" end>Index</NavLink>
          {Object.entries(SECTIONS).map(([path, [label]]) => (
            <NavLink key={path} to={`/design/${path}`}>{label}</NavLink>
          ))}
        </nav>
      </header>
      <main className="page lab">
        <h1>{entry ? entry[0] : 'Design notes and screen gallery'}</h1>
        {Section ? (
          <Section />
        ) : (
          <>
            <p className="lab__lede">Working documents for the prototype. None of this is part of the product a host or player sees.</p>
            <section className="section">
              <h2>Product screens</h2>
              <table className="table">
                <thead><tr><th>Screen</th><th>Role</th><th>Address</th></tr></thead>
                <tbody>
                  {ROUTES.map(([path, name, role]) => (
                    <tr key={path}>
                      <td><Link to={path}>{name}</Link></td>
                      <td>{role}</td>
                      <td><code>{path}</code></td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {import.meta.env.DEV && (
                <p style={{ marginTop: 16 }}>
                  <Link to="/dev/scenarios">Scenario selector</Link> (development builds only) drives failures and demo players.
                </p>
              )}
            </section>
          </>
        )}
      </main>
    </>
  )
}
