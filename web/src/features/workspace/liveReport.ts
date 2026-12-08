import type { Report } from '../../services/live/api'

const PALETTE = ['#257de0', '#f47230', '#00b894']

/** Running totals after each question that changed a score. An undo counts at the question it corrects. */
export function chartSeries(r: Pick<Report, 'ledger' | 'stages' | 'standings'>, stageId: string, ids: string[]) {
  const order = r.stages.map((s) => s.id)
  const entries = r.ledger.filter((e) => !stageId || e.stageId === stageId)
  const questions = [...new Map(entries.map((e) => [`${e.stageId}:${e.question}`, { stageId: e.stageId, question: e.question }])).values()]
    .sort((a, b) => order.indexOf(a.stageId) - order.indexOf(b.stageId) || a.question - b.question)
  const stageName = (id: string) => r.stages.find((s) => s.id === id)?.name ?? ''
  return {
    labels: ['Start', ...questions.map((q) => (r.stages.length > 1 ? `${stageName(q.stageId)}, Q${q.question}` : `Question ${q.question}`))],
    boundaries: r.stages.length < 2 ? [] : questions.flatMap((q, i) => (i === 0 || questions[i - 1].stageId !== q.stageId ? [{ index: i, name: stageName(q.stageId) }] : [])),
    series: ids.map((id, i) => {
      const own = entries.filter((e) => e.contestantId === id)
      let total = 0
      return {
        id,
        name: r.standings.find((s) => s.participantId === id)?.name ?? '',
        color: PALETTE[i % PALETTE.length],
        emphasis: true,
        values: [0, ...questions.map((q) => (total += own.filter((e) => e.stageId === q.stageId && e.question === q.question).reduce((sum, e) => sum + e.delta, 0)))],
      }
    }),
  }
}
