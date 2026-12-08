/** The report of a real event. Every figure comes from the server; Report.java says what each one means. */
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { Button, buttonClass, Empty, Notice } from '../../components/ui'
import { rejection } from '../../domain/messages'
import { normaliseCode } from '../../domain/roomCode'
import { signed } from '../../domain/selectors'
import { useLoad } from '../../services/live/api'
import type { Counts, Report } from '../../services/live/api'
import { duration, timeOfDay } from '../host/panels'
import { chartSeries } from './liveReport'
import { ScoreChart } from './ScoreChart'
import './workspace.css'

const FILES = [
  ['standings.csv', 'Standings'],
  ['stages.csv', 'Stage standings'],
  ['roster.csv', 'Players and teams'],
  ['answers.csv', 'Answers'],
  ['scores.csv', 'Score ledger'],
  ['report.json', 'Report (JSON)'],
  ['history.json', 'History (JSON)'],
] as const
const NONE: Counts = { buzzes: 0, correct: 0, partial: 0, incorrect: 0, passed: 0, voided: 0, answered: 0 }
/** Three lines stay apart for colour-blind readers even when they cross. */
const MAX_COMPARED = 3

export function LiveReportPage() {
  const code = normaliseCode(useParams().code ?? '')
  const { data, failure, reload } = useLoad<Report>(`/rooms/${code}/report`)
  useTitle(data ? `Report: ${data.event.name}` : 'Report')
  if (failure)
    return (
      <Shell narrow>
        <Empty
          title={failure.code === 'UNAUTHORIZED' ? 'This report is for the event’s organisers' : rejection(failure.code).title}
          actions={<><Link className={buttonClass()} to="/workspace">Your events</Link><Button onClick={reload}>Try again</Button></>}
        >
          {failure.code === 'UNAUTHORIZED' ? 'Open it in the browser that hosts the event, or sign in to the account it’s saved in.' : (failure.detail ?? rejection(failure.code).next)}
        </Empty>
      </Shell>
    )
  if (!data) return <Shell><p role="status">Building the report…</p></Shell>
  return <ReportView report={data} />
}

function ReportView({ report: r }: { report: Report }) {
  const [stageId, setStage] = useState('')
  const team = r.event.participation === 'team'
  const finished = r.event.status === 'finished'
  const noun = team ? 'Team' : 'Player'
  const stage = r.stages.find((s) => s.id === stageId)
  const rows = stage ? stage.standings : r.standings
  const tally = (id: string) => {
    const found = r.tallies.find((t) => t.contestantId === id)
    return (stageId ? found?.byStage[stageId] : found?.all) ?? NONE
  }
  const where = (line: { stageId: string; question: number }) => {
    const name = r.stages.length > 1 && r.stages.find((s) => s.id === line.stageId)?.name
    return `${name ? `${name}, ` : ''}Q${line.question}`
  }
  const winners = r.standings.filter((s) => s.rank === 1)
  const manual = r.ledger.filter((e) => !['correct', 'incorrect', 'partial'].includes(e.action))

  return (
    <Shell className="report">
      <p className="eyebrow">
        Event report · {new Date(r.event.createdAt).toLocaleDateString([], { day: 'numeric', month: 'long', year: 'numeric' })}
        {!finished && ' · still in progress'}
      </p>
      <h1>{r.event.name}</h1>
      <p className="report__headline">
        {!r.ledger.length || !winners.length ? (
          'No points have been scored.'
        ) : winners.length > 3 ? (
          `${winners.length} share first place with ${winners[0].score} points.`
        ) : (
          <>
            <strong>{winners.map((w) => w.name).join(' and ')}</strong> {winners.length > 1 ? 'tie' : finished ? 'won' : 'leads'} with {winners[0].score} points.
          </>
        )}
      </p>
      {r.truncated && <Notice tone="hold" title="This is a very large event">Some lists below stop early. The downloads contain more.</Notice>}

      <div className="report__tools no-print">
        {r.stages.length > 1 && (
          <label>
            Stage
            <select className="select select--sm" value={stageId} onChange={(e) => setStage(e.target.value)}>
              <option value="">Whole event</option>
              {r.stages.filter((s) => s.status !== 'upcoming').map((s) => (
                <option key={s.id} value={s.id}>{s.name}</option>
              ))}
            </select>
          </label>
        )}
        <span className="grow" />
        <details className="report__downloads">
          <summary className={buttonClass({ size: 'sm' })}>Download…</summary>
          <ul>
            {FILES.map(([file, label]) => (
              <li key={file}><a href={`/api/v1/rooms/${r.event.code}/export/${file}`} download>{label}</a></li>
            ))}
          </ul>
        </details>
        <Button size="sm" onClick={() => window.print()}>Print or save as PDF</Button>
        <Link className={buttonClass({ size: 'sm', variant: 'primary' })} to={`/replay/${r.event.code}`}>Replay</Link>
      </div>

      <section className="section">
        <h2>{stage ? `${stage.name} standings` : finished ? 'Final standings' : 'Standings so far'}</h2>
        <div className="table-wrap">
          <table className="table report__table">
            <thead>
              <tr>
                <th>Rank</th>
                <th>{noun}</th>
                <th className="r">Points</th>
                <th className="r">Buzzes won</th>
                <th className="r">Right / answered</th>
                <th className="r">Accuracy</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((s) => {
                const c = tally(s.participantId)
                return (
                  <tr key={s.participantId}>
                    <td className="num">{s.tied ? '=' : ''}{s.rank}</td>
                    <td><strong>{s.name}</strong></td>
                    <td className="r"><strong>{s.score}</strong></td>
                    <td className="r">{c.buzzes}</td>
                    <td className="r">{c.correct} / {c.answered}</td>
                    <td className="r">{c.answered ? `${Math.round((c.correct / c.answered) * 100)}%` : '—'}</td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
        {rows.length === 0 && <p className="muted">Nobody competed.</p>}
        <p className="small muted">
          Buzzes won are presses the server accepted; presses that came too late are not stored. “Answered” leaves out passed and voided answers. Part marks count as answered but not right.
        </p>
        <dl className="report__facts">
          {([
            ['Length', duration(r.event.startedAt, r.event.finishedAt)],
            ['Asked to join', r.event.registered],
            ['Competed', r.event.competing],
            ['Questions opened', r.totals.questionsOpened],
            ['Answered', r.totals.questionsAnswered],
            ['Correct', r.totals.correct],
            ['Part marks', r.totals.partial],
            ['Incorrect', r.totals.incorrect],
            ['Passed', r.totals.passed],
            ['Voided', r.totals.voided],
          ] as const).map(([term, value]) => (
            <div key={term}>
              <dt>{term}</dt>
              <dd className="num">{value}</dd>
            </div>
          ))}
        </dl>
      </section>

      <Progression report={r} stageId={stageId} />

      {r.stages.length > 1 && !stageId && (
        <section className="section">
          <h2>Points by stage</h2>
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th>{noun}</th>
                  {r.stages.map((s) => <th key={s.id} className="r">{s.name}</th>)}
                  <th className="r">Total</th>
                </tr>
              </thead>
              <tbody>
                {r.standings.map((row) => (
                  <tr key={row.participantId}>
                    <td>{row.name}</td>
                    {r.stages.map((s) => <td key={s.id} className="r">{s.standings.find((x) => x.participantId === row.participantId)?.score ?? '—'}</td>)}
                    <td className="r"><strong>{row.score}</strong></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="small muted">— means they did not play that stage.</p>
        </section>
      )}

      {team && (
        <section className="section">
          <h2>Who earned it</h2>
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th>Player</th>
                  <th>Team</th>
                  <th className="r">Buzzes won</th>
                  <th className="r">Right / answered</th>
                  <th className="r">Points from answers</th>
                </tr>
              </thead>
              <tbody>
                {r.people
                  .filter((p) => p.counts.buzzes > 0 || p.status === 'active' || p.status === 'suspended')
                  .sort((a, b) => b.points - a.points || a.name.localeCompare(b.name))
                  .map((p) => (
                    <tr key={p.id}>
                      <td>{p.name}</td>
                      <td>{p.team ?? '—'}</td>
                      <td className="r">{p.counts.buzzes}</td>
                      <td className="r">{p.counts.correct} / {p.counts.answered}</td>
                      <td className="r">{signed(p.points)}</td>
                    </tr>
                  ))}
              </tbody>
            </table>
          </div>
          <p className="small muted">Bonuses and penalties go to the team, so they are not counted here.</p>
        </section>
      )}

      <section className="section">
        <h2>Manual score changes</h2>
        {manual.length ? (
          <ul className="activity">
            {manual.map((e) => (
              <li key={e.seq}>
                <span className="num muted">{timeOfDay(e.at)}</span> {e.contestant} {signed(e.delta)} · {e.action} by {e.by} · {where(e)}
                {e.note && <span className="muted"> · {e.note}</span>}
              </li>
            ))}
          </ul>
        ) : (
          <p className="muted">None. Every point came from judging.</p>
        )}
      </section>

      <details className="section">
        <summary>Every accepted buzz ({r.answers.length})</summary>
        <div className="table-wrap report__scroll">
          <table className="table">
            <thead>
              <tr>
                <th>Question</th>
                <th>Attempt</th>
                <th>Place</th>
                <th>Player</th>
                <th>Result</th>
                <th className="r">Points</th>
                <th>Judged by</th>
                <th className="r">Received after</th>
              </tr>
            </thead>
            <tbody>
              {r.answers.filter((a) => !stageId || a.stageId === stageId).map((a, i) => (
                <tr key={i}>
                  <td>{where(a)}</td>
                  <td className="num">{a.attempt}</td>
                  <td className="num">{a.position}</td>
                  <td>{a.participant}{team && <span className="muted"> · {a.contestant}</span>}</td>
                  <td>{a.result ?? (a.outcome ? 'not reached' : 'open')}</td>
                  <td className="r">{a.points === null ? '' : signed(a.points)}{a.undone && <span className="muted"> undone</span>}</td>
                  <td>{a.judgedBy}</td>
                  <td className="r">{(a.offsetMs / 1000).toFixed(2)} s</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className="small muted">“Received after” is when the server handled the press. It includes the network, so it is not a reaction time.</p>
      </details>
    </Shell>
  )
}

function Progression({ report: r, stageId }: { report: Report; stageId: string }) {
  const [compared, setCompared] = useState<string[]>([])
  const shown = compared.length ? compared : r.standings.slice(0, MAX_COMPARED).map((s) => s.participantId)
  const chart = chartSeries(r, stageId, shown)
  return (
    <section className="section">
      <h2>How the scores moved</h2>
      {chart.labels.length < 2 ? (
        <p className="muted">Nothing to plot yet.</p>
      ) : (
        <>
          {r.standings.length > MAX_COMPARED && (
            <div className="row row--wrap no-print report__compare">
              <span className="small muted">Showing {compared.length ? 'your choice' : 'the leaders'}.</span>
              <select className="select select--sm" aria-label="Add to the chart" value="" onChange={(e) => e.target.value && setCompared([...compared, e.target.value].slice(-MAX_COMPARED))}>
                <option value="">Compare (up to {MAX_COMPARED})…</option>
                {r.standings.filter((s) => !compared.includes(s.participantId)).map((s) => (
                  <option key={s.participantId} value={s.participantId}>{s.name}</option>
                ))}
              </select>
              {compared.length > 0 && <Button size="sm" variant="quiet" onClick={() => setCompared([])}>Back to the leaders</Button>}
            </div>
          )}
          <ScoreChart {...chart} />
          <details>
            <summary>Same figures as a table</summary>
            <div className="table-wrap report__scroll">
              <table className="table">
                <thead>
                  <tr>
                    <th>After</th>
                    {chart.series.map((s) => <th key={s.id} className="r">{s.name}</th>)}
                  </tr>
                </thead>
                <tbody>
                  {chart.labels.map((label, i) => (
                    <tr key={i}>
                      <td>{label}</td>
                      {chart.series.map((s) => <td key={s.id} className="r">{s.values[i]}</td>)}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </details>
        </>
      )}
    </section>
  )
}
