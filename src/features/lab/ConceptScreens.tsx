/**
 * Static mock-ups of the three directions explored before choosing. They are
 * pictures, not working screens: nothing here connects to a room.
 */
import '@fontsource/ibm-plex-sans/400.css'
import '@fontsource/ibm-plex-sans/600.css'
import '@fontsource-variable/bricolage-grotesque'
import '@fontsource-variable/newsreader'
import '@fontsource-variable/instrument-sans'
import './concepts.css'

const TEAMS = [
  ['Kites', 45],
  ['Monsoon', 40],
  ['Compass', 25],
  ['Anvil', 20],
] as const

/* ───────── A · Rack: broadcast and timing equipment ───────── */

const cells = (text: string) => text.split('').map((c, i) => <b key={i}>{c}</b>)

export const RackHome = () => (
  <div className="ca ca-home">
    <header><span>LIVELIGHT / RACK</span><span>NEW EVENT · ARCHIVE · PRACTICE</span></header>
    <div className="ca-home__grid">
      <section>
        <label>ROOM CODE</label>
        <div className="ca-cells">{cells('QUE')}<b className="ca-cursor" /><b /></div>
        <div className="ca-btn ca-btn--on">JOIN ⏎</div>
        <p>Enter the code shown by your host.</p>
      </section>
      <section>
        <label>HOST</label>
        <h1>Phones in. Buzzers out.</h1>
        <table>
          <tbody>
            <tr><td>MODE</td><td>Classic · Ranked · Rebound</td></tr>
            <tr><td>ENTRY</td><td>Code or QR, no account</td></tr>
            <tr><td>SCORING</td><td>Logged, reversible</td></tr>
          </tbody>
        </table>
        <div className="ca-btn">CREATE EVENT</div>
      </section>
    </div>
  </div>
)

export const RackHost = () => (
  <div className="ca ca-host">
    <header><span>FRIDAY QUIZ · QUALIFIER · Q04/10</span><span className="ca-tally">● ON AIR</span><span>QUEST · 12/12 LINK</span></header>
    <aside>
      {TEAMS.map(([n, s], i) => (
        <div key={n} className="ca-strip" data-on={i === 1 || undefined}>
          <i />
          <strong>{s}</strong>
          <span>{n}</span>
        </div>
      ))}
    </aside>
    <main>
      <div className="ca-lcd">
        <label>FIRST IN</label>
        <h2>MONSOON</h2>
        <p>Meera K. &nbsp; T+00.842 &nbsp; rx order 1</p>
      </div>
      <div className="ca-time">00:08.4</div>
      <ol>
        <li><span>1</span>Monsoon<span>+0.000</span></li>
        <li><span>2</span>Kites<span>+0.214</span></li>
        <li><span>3</span>Anvil<span>+0.590</span></li>
      </ol>
    </main>
    <footer>
      {['ARM', 'CLOSE', 'CORRECT', 'WRONG', 'PARTIAL', 'VOID', 'NEXT', 'HOLD'].map((k) => (
        <div key={k} className="ca-key" data-lit={k === 'CORRECT' || k === 'WRONG' || undefined}><i />{k}</div>
      ))}
    </footer>
  </div>
)

export const RackPhone = () => (
  <div className="ca ca-phone">
    <header><span>QUEST</span><span>● LINK OK</span></header>
    <div className="ca-lcd">
      <label>STATUS</label>
      <h2>ARMED</h2>
      <p>Q04 · Monsoon · Meera K.</p>
    </div>
    <div className="ca-pad"><i />PRESS</div>
    <footer><span>TEAM 40</span><span>POS 2/4</span></footer>
  </div>
)

export const RackDisplay = () => (
  <div className="ca ca-display">
    <header><span>FRIDAY QUIZ</span><span className="ca-time">00:08</span></header>
    <div className="ca-lower">
      <span>FIRST IN</span>
      <h1>MONSOON</h1>
      <p>Meera K.</p>
    </div>
    <footer>
      {TEAMS.map(([n, s]) => (
        <div key={n}><span>{n}</span><strong>{s}</strong></div>
      ))}
    </footer>
  </div>
)

/* ───────── B · Showtime: tactile game show ───────── */

const Bulbs = () => <div className="cb-bulbs">{Array.from({ length: 28 }, (_, i) => <i key={i} />)}</div>

export const ShowHome = () => (
  <div className="cb cb-home">
    <header>livelight!</header>
    <h1>Hands off.<br />Phones up.</h1>
    <div className="cb-dome"><span>BUZZ</span></div>
    <div className="cb-ticket">
      <div><label>Got a room code?</label><b>QUEST</b></div>
      <div className="cb-btn">Jump in</div>
    </div>
    <div className="cb-btn cb-btn--alt">Host a show</div>
  </div>
)

export const ShowHost = () => (
  <div className="cb cb-host">
    <header><span>Friday Quiz</span><span className="cb-q">Question 4</span><span>QUEST</span></header>
    <Bulbs />
    <div className="cb-podiums">
      {TEAMS.map(([n, s], i) => (
        <div key={n} data-lit={i === 1 || undefined}>
          {i === 1 && <p>Meera K.</p>}
          <div className="cb-plate">{n}</div>
          <strong>{s}</strong>
        </div>
      ))}
    </div>
    <footer>
      <div className="cb-btn cb-btn--yes">Right! +10</div>
      <div className="cb-btn cb-btn--no">Nope −5</div>
      <div className="cb-btn cb-btn--alt">Next</div>
    </footer>
  </div>
)

export const ShowPhone = () => (
  <div className="cb cb-phone">
    <header>Monsoon · Meera</header>
    <h1>GO GO GO!</h1>
    <div className="cb-dome"><span>BUZZ</span></div>
    <footer>40 points · 2nd place</footer>
  </div>
)

export const ShowDisplay = () => (
  <div className="cb cb-display">
    <Bulbs />
    <p>Question 4 · first in</p>
    <div className="cb-slab"><h1>Monsoon!</h1></div>
    <div className="cb-scores">
      {TEAMS.map(([n, s]) => (
        <span key={n}>{n} <b>{s}</b></span>
      ))}
    </div>
    <Bulbs />
  </div>
)

/* ───────── C · Scoresheet: typography-led ───────── */

export const SheetHome = () => (
  <div className="cc cc-home">
    <header><em>LiveLight</em><span>Create · Archive · Practice</span></header>
    <h1>Turn your phone<br />into a <em>buzzer.</em></h1>
    <div className="cc-entry"><label>Room code</label><b>QUEST</b><span>Join →</span></div>
    <p className="cc-link">Or create a competition →</p>
    <ol>
      <li><em>i.</em>People join with a code.</li>
      <li><em>ii.</em>You open the buzzer.</li>
      <li><em>iii.</em>The scoresheet keeps itself.</li>
    </ol>
  </div>
)

const SHEET = [
  ['Kites', ['10', '', '10', '', '', ''], 45],
  ['Monsoon', ['', '10', '', '●', '', ''], 40],
  ['Compass', ['', '', '−5', '', '', ''], 25],
  ['Anvil', ['', '', '', '', '', ''], 20],
] as const

export const SheetHost = () => (
  <div className="cc cc-host">
    <header><h2>Friday Quiz</h2><span>Qualifier · room QUEST · 12 present</span></header>
    <table>
      <thead>
        <tr><th />{[1, 2, 3, 4, 5, 6].map((q) => <th key={q} data-now={q === 4 || undefined}>{q}</th>)}<th>Total</th></tr>
      </thead>
      <tbody>
        {SHEET.map(([name, marks, total]) => (
          <tr key={name} data-now={name === 'Monsoon' || undefined}>
            <th>{name}</th>
            {marks.map((m, i) => <td key={i} data-now={i === 3 || undefined}>{m}</td>)}
            <td>{total}</td>
          </tr>
        ))}
      </tbody>
    </table>
    <footer>
      <p><em>Monsoon</em> buzzed first. Meera K. is answering.</p>
      <div><span className="cc-act">Correct (c)</span><span>Incorrect (x)</span><span>Partial (p)</span><span>Void (v)</span></div>
    </footer>
  </div>
)

export const SheetPhone = () => (
  <div className="cc cc-phone">
    <header>Monsoon, Meera K.</header>
    <h1><em>Now.</em></h1>
    <p>Question four. The buzzer is open.</p>
    <div className="cc-ring">Buzz</div>
    <footer>40 points, joint second</footer>
  </div>
)

export const SheetDisplay = () => (
  <div className="cc cc-display">
    <header>Friday Quiz, question four</header>
    <h1><em>Monsoon</em></h1>
    <table>
      <tbody>
        {TEAMS.map(([n, s], i) => (
          <tr key={n}><td>{i + 1}</td><th>{n}</th><td>{s}</td></tr>
        ))}
      </tbody>
    </table>
  </div>
)
