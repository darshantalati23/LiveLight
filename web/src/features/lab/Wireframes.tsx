/** Low-fidelity journeys: structure and order only. */
type Block =
  | ['title' | 'text' | 'button' | 'primary' | 'input' | 'bar' | 'circle', string]
  | ['box', string, number]
  | ['list', number]
  | ['split', Block[], Block[]]

interface Frame {
  caption: string
  blocks: Block[]
}

interface Journey {
  name: string
  device: 'phone' | 'wide'
  frames: Frame[]
}

const JOURNEYS: Journey[] = [
  {
    name: 'Player: join and buzz',
    device: 'phone',
    frames: [
      { caption: '1. Enter the code', blocks: [['title', 'Join'], ['input', 'Room code'], ['primary', 'Join'], ['text', 'or scan the QR']] },
      { caption: '2. Say who you are', blocks: [['title', 'Event name'], ['input', 'Your name'], ['input', 'Team (if any)'], ['primary', 'Join event']] },
      { caption: '3. Wait', blocks: [['bar', 'lamps off'], ['text', 'event · name · link'], ['title', 'Get ready'], ['circle', 'WAIT'], ['text', 'score · more']] },
      { caption: '4. Buzz', blocks: [['bar', 'lamps green'], ['text', 'event · name · link'], ['title', 'Buzz now'], ['circle', 'BUZZ'], ['text', 'score · more']] },
      { caption: '5. Server answers', blocks: [['bar', 'lamps amber'], ['text', 'event · name · link'], ['title', 'You’re in / Name was first'], ['circle', 'YOU / LOCKED'], ['text', 'score · more']] },
    ],
  },
  {
    name: 'Host: set up and run',
    device: 'wide',
    frames: [
      { caption: '1. Create', blocks: [['title', 'Create a competition'], ['split', [['input', 'Name'], ['input', 'Individuals / teams'], ['text', 'Advanced sections (closed)']], [['box', 'Summary', 50], ['primary', 'Create']]]] },
      { caption: '2. Lobby', blocks: [['text', 'event · lobby'], ['split', [['title', 'CODE'], ['box', 'QR', 50], ['text', 'copy · lock']], [['text', '12 connected · 10 ready'], ['list', 5], ['primary', 'Start']]]] },
      { caption: '3. Ready', blocks: [['text', 'event · Q3 · code · connected'], ['bar', 'lamps off'], ['split', [['title', 'Buzzer closed'], ['box', 'Q3', 56], ['primary', 'Open buzzer (A)']], [['text', 'Scores'], ['list', 5]]]] },
      { caption: '4. Judge', blocks: [['text', 'event · Q3 · code · connected'], ['bar', 'lamps amber'], ['split', [['title', 'Answer needed'], ['box', 'NAME + team', 56], ['primary', 'Correct · Incorrect · Partial']], [['text', 'Scores'], ['list', 5]]]] },
      { caption: '5. Next or finish', blocks: [['bar', 'lamps green'], ['split', [['title', 'Correct'], ['box', 'NAME +10', 56], ['primary', 'Next question (N)']], [['text', 'Scores updated'], ['list', 5]]]] },
    ],
  },
  {
    name: 'Audience: the projector',
    device: 'wide',
    frames: [
      { caption: 'Join', blocks: [['split', [['title', 'CODE'], ['text', 'address']], [['box', 'QR', 80]]]] },
      { caption: 'Open', blocks: [['bar', 'lamps green'], ['box', 'BUZZ / countdown', 90]] },
      { caption: 'Winner', blocks: [['bar', 'lamps amber'], ['box', 'NAME, huge', 90]] },
      { caption: 'Standings', blocks: [['title', 'Leaderboard'], ['list', 6]] },
      { caption: 'Final', blocks: [['title', 'Final result'], ['split', [['box', '2', 50]], [['box', '1  /  3', 70]]]] },
    ],
  },
  {
    name: 'Co-host, spectator, administrator',
    device: 'wide',
    frames: [
      { caption: 'Co-host accepts', blocks: [['title', 'Help run this event'], ['list', 3], ['primary', 'Accept']] },
      { caption: 'Co-host desk (only permitted keys)', blocks: [['bar', 'state'], ['split', [['box', 'current answer', 60], ['primary', 'Correct · Incorrect']], [['list', 5]]]] },
      { caption: 'Spectator (phone)', blocks: [['text', 'event · live'], ['title', 'Kites is answering'], ['list', 5]] },
      { caption: 'Admin rooms', blocks: [['text', 'Platform console'], ['split', [['list', 5]], [['input', 'search · filter'], ['list', 6]]]] },
      { caption: 'Report and replay', blocks: [['title', 'Winner'], ['list', 4], ['box', 'score progression', 40], ['bar', 'scrubber']] },
    ],
  },
]

function Blocks({ blocks }: { blocks: Block[] }) {
  return (
    <>
      {blocks.map((block, i) => {
        if (block[0] === 'split')
          return (
            <div key={i} className="wf__split">
              <div><Blocks blocks={block[1]} /></div>
              <div><Blocks blocks={block[2]} /></div>
            </div>
          )
        if (block[0] === 'list')
          return (
            <div key={i} className="wf__list">
              {Array.from({ length: block[1] }, (_, j) => <i key={j} />)}
            </div>
          )
        if (block[0] === 'box') return <div key={i} className="wf__box" style={{ minHeight: block[2] }}>{block[1]}</div>
        return <div key={i} className={`wf__${block[0]}`}>{block[1]}</div>
      })}
    </>
  )
}

export function Wireframes() {
  return (
    <>
      <p className="lab__lede">Principal journeys at low fidelity. Boxes show order and priority, not appearance.</p>
      {JOURNEYS.map((journey) => (
        <section key={journey.name} className="section">
          <h2>{journey.name}</h2>
          <ol className="wf" data-device={journey.device}>
            {journey.frames.map((frame) => (
              <li key={frame.caption}>
                <div className="wf__frame"><Blocks blocks={frame.blocks} /></div>
                <p>{frame.caption}</p>
              </li>
            ))}
          </ol>
        </section>
      ))}
    </>
  )
}
