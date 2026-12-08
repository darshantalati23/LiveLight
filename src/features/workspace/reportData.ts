/** Report figures derived from history. The backend should own these in production. */
import { contestantIds, contestantName, standings } from '../../domain/selectors'
import type { Room } from '../../domain/types'

export interface ReportFilter {
  stageId: string
  contestantId: string
}

export function facts(room: Room, filter: ReportFilter) {
  const log = room.log.filter(
    (l) => !l.practice && (!filter.stageId || l.stageId === filter.stageId) && (!filter.contestantId || l.contestantId === filter.contestantId),
  )
  const judged = log.filter((l) => l.kind === 'judge')
  const count = (result: string) => judged.filter((l) => l.result === result).length
  return {
    questions: new Set(judged.map((l) => `${l.stageId}:${l.question}`)).size,
    correct: count('correct'),
    partial: count('partial'),
    incorrect: count('incorrect'),
    voided: count('void'),
  }
}

export function contestantStats(room: Room, filter: ReportFilter) {
  const inScope = room.log.filter((l) => !l.practice && (!filter.stageId || l.stageId === filter.stageId))
  return standings(room, { stageId: filter.stageId || undefined })
    .filter((s) => !filter.contestantId || s.contestantId === filter.contestantId)
    .map((s) => {
      const mine = inScope.filter((l) => l.contestantId === s.contestantId)
      const judged = mine.filter((l) => l.kind === 'judge' && l.result !== 'void')
      const right = judged.filter((l) => l.result === 'correct').length
      return {
        ...s,
        buzzWins: mine.filter((l) => l.kind === 'buzz' && l.position === 1).length,
        right,
        answered: judged.length,
      }
    })
}

export function progression(room: Room, stageId: string, highlight: string) {
  const entries = room.scores.filter((e) => !stageId || e.stageId === stageId)
  const questions: { key: string; stageId: string; question: number }[] = []
  for (const l of room.log) {
    if ((l.kind !== 'judge' && l.kind !== 'score') || l.practice) continue
    if (stageId && l.stageId !== stageId) continue
    const key = `${l.stageId}:${l.question}`
    if (!questions.some((q) => q.key === key)) questions.push({ key, stageId: l.stageId, question: l.question })
  }
  const stageName = (id: string) => room.stages.find((s) => s.id === id)?.name ?? ''
  const labels = ['Start', ...questions.map((q) => (room.stages.length > 1 ? `${stageName(q.stageId)}, Q${q.question}` : `Question ${q.question}`))]
  const boundaries = questions.reduce<{ index: number; name: string }[]>(
    (list, q, i) => (i === 0 || questions[i - 1].stageId !== q.stageId ? [...list, { index: i, name: stageName(q.stageId) }] : list),
    [],
  )

  // Colour follows the contestant across every filter.
  const leaders = standings(room).slice(0, 3).map((s) => s.contestantId)
  const palette = ['#257de0', '#f47230', '#00b894']

  const series = contestantIds(room).map((id) => {
    let total = 0
    const values = [0]
    for (const q of questions) {
      total += entries.filter((e) => e.contestantId === id && `${e.stageId}:${e.question}` === q.key).reduce((sum, e) => sum + e.delta, 0)
      values.push(total)
    }
    const emphasis = highlight ? id === highlight : leaders.includes(id)
    const color = !emphasis ? 'var(--rule-strong)' : leaders.includes(id) ? palette[leaders.indexOf(id)] : 'var(--ink)'
    return { id, name: contestantName(room, id), values, color, emphasis }
  })

  return { series, labels, boundaries }
}
