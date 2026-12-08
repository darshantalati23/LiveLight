/** Client-side exports. Production should generate these on the server. */
import { contestantName, standings } from '../../domain/selectors'
import type { Room } from '../../domain/types'

const cell = (value: string | number) => {
  let text = String(value)
  // Stop spreadsheet programs treating player-typed names as formulas.
  if (typeof value === 'string' && /^[=+\-@\t\r]/.test(text)) text = `'${text}`
  return /[",\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

export function standingsCsv(room: Room): string {
  return [['rank', 'name', 'score'], ...standings(room).map((s) => [s.rank, s.name, s.score])].map((row) => row.map(cell).join(',')).join('\r\n')
}

export function historyCsv(room: Room): string {
  const stage = (id: string) => room.stages.find((s) => s.id === id)?.name ?? ''
  return [
    ['time', 'stage', 'question', 'name', 'action', 'points', 'by', 'note'],
    ...room.scores.map((e) => [new Date(e.at).toISOString(), stage(e.stageId), e.question, contestantName(room, e.contestantId), e.action, e.delta, e.by, e.note]),
  ]
    .map((row) => row.map(cell).join(','))
    .join('\r\n')
}

export function eventJson(room: Room): string {
  // Credentials never leave in an export.
  const { recoveryKey: _key, organizers: _organizers, config, ...rest } = room
  const { passcode: _passcode, ...publicConfig } = config
  return JSON.stringify({ ...rest, config: publicConfig, standings: standings(room) }, null, 2)
}

export function download(filename: string, content: string, type: string) {
  const url = URL.createObjectURL(new Blob([content], { type }))
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.click()
  URL.revokeObjectURL(url)
}

export const fileSlug = (room: Room) => `livelight-${room.code}-${room.config.name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')}`
