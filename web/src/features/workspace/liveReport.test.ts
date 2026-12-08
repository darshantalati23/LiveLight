import { expect, it } from 'vitest'
import type { LedgerLine, Report } from '../../services/live/api'
import { chartSeries } from './liveReport'

const line = (stageId: string, question: number, contestantId: string, delta: number) => ({ stageId, question, contestantId, delta }) as LedgerLine
const report = {
  stages: [{ id: 's1', name: 'Heats' }, { id: 's2', name: 'Final' }],
  standings: [{ participantId: 'a', name: 'Asha' }, { participantId: 'b', name: 'Bilal' }],
  // Written in the order it happened: the last entry undoes Asha's first answer after the final had begun.
  ledger: [line('s1', 1, 'a', 10), line('s1', 2, 'b', -5), line('s2', 1, 'b', 20), line('s1', 1, 'a', -10)],
} as Report

it('adds up scores question by question, with negatives, stages and late undos', () => {
  const chart = chartSeries(report, '', ['a', 'b'])
  expect(chart.labels).toEqual(['Start', 'Heats, Q1', 'Heats, Q2', 'Final, Q1'])
  expect(chart.series.map((s) => s.values)).toEqual([[0, 0, 0, 0], [0, 0, -5, 15]])
  expect(chart.boundaries).toEqual([{ index: 0, name: 'Heats' }, { index: 2, name: 'Final' }])
})

it('starts again from zero for one stage', () => {
  expect(chartSeries(report, 's2', ['b']).series[0].values).toEqual([0, 20])
})
