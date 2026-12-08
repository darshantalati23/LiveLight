/**
 * Score progression. Only the leading three carry colour (the largest set that
 * stays separable for colour-blind readers when lines cross); the rest are
 * recessive. Identity is also given by end labels, the legend and a table view.
 */
import { useLayoutEffect, useRef, useState } from 'react'

export interface Series {
  id: string
  name: string
  values: number[]
  color: string
  emphasis: boolean
}

const HEIGHT = 280
const PAD = { top: 12, right: 116, bottom: 30, left: 36 }

function niceStep(range: number) {
  const raw = range / 4 || 1
  const power = 10 ** Math.floor(Math.log10(raw))
  return power * ([1, 2, 5, 10].find((m) => m * power >= raw) ?? 10)
}

export function ScoreChart({ series, labels, boundaries }: { series: Series[]; labels: string[]; boundaries: { index: number; name: string }[] }) {
  const ref = useRef<HTMLDivElement>(null)
  const [width, setWidth] = useState(640)
  const [hover, setHover] = useState<number | null>(null)

  useLayoutEffect(() => {
    const el = ref.current!
    const observer = new ResizeObserver(() => setWidth(Math.max(300, el.clientWidth)))
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  const all = series.flatMap((s) => s.values)
  const step = niceStep(Math.max(0, ...all) - Math.min(0, ...all))
  const min = Math.floor(Math.min(0, ...all) / step) * step
  const max = Math.max(step, Math.ceil(Math.max(0, ...all) / step) * step)
  const innerW = width - PAD.left - PAD.right
  const innerH = HEIGHT - PAD.top - PAD.bottom
  const x = (i: number) => PAD.left + (labels.length > 1 ? (i / (labels.length - 1)) * innerW : 0)
  const y = (v: number) => PAD.top + innerH - ((v - min) / (max - min)) * innerH
  const ticks = Array.from({ length: Math.round((max - min) / step) + 1 }, (_, i) => min + i * step)
  const ordered = [...series].sort((a, b) => Number(a.emphasis) - Number(b.emphasis))

  // Nudge end labels apart so they never overlap.
  const ends = series
    .filter((s) => s.emphasis)
    .map((s) => ({ ...s, at: y(s.values[s.values.length - 1]) }))
    .sort((a, b) => a.at - b.at)
  ends.forEach((e, i) => {
    if (i && e.at - ends[i - 1].at < 15) e.at = ends[i - 1].at + 15
  })

  const move = (clientX: number) => {
    const left = ref.current!.getBoundingClientRect().left
    const i = Math.round(((clientX - left - PAD.left) / innerW) * (labels.length - 1))
    setHover(Math.max(0, Math.min(labels.length - 1, i)))
  }

  return (
    <div className="chart" ref={ref}>
      <ul className="chart__legend">
        {ends.map((s) => (
          <li key={s.id}>
            <i style={{ background: s.color }} />
            {s.name}
          </li>
        ))}
        {series.some((s) => !s.emphasis) && (
          <li>
            <i style={{ background: 'var(--rule-strong)' }} />
            Others
          </li>
        )}
      </ul>
      <svg
        width={width}
        height={HEIGHT}
        role="img"
        aria-label="Cumulative score after each question. A table of the same values follows."
        tabIndex={0}
        onPointerMove={(e) => move(e.clientX)}
        onPointerLeave={() => setHover(null)}
        onBlur={() => setHover(null)}
        onKeyDown={(e) => {
          if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return
          e.preventDefault()
          setHover((h) => Math.max(0, Math.min(labels.length - 1, (h ?? 0) + (e.key === 'ArrowRight' ? 1 : -1))))
        }}
      >
        {ticks.map((t) => (
          <g key={t}>
            <line x1={PAD.left} x2={PAD.left + innerW} y1={y(t)} y2={y(t)} stroke={t === 0 ? 'var(--rule-strong)' : 'var(--rule)'} />
            <text x={PAD.left - 8} y={y(t) + 4} textAnchor="end">{t}</text>
          </g>
        ))}
        {boundaries.map((b) => (
          <g key={b.index}>
            {b.index > 0 && <line x1={x(b.index)} x2={x(b.index)} y1={PAD.top} y2={PAD.top + innerH} stroke="var(--rule-strong)" />}
            <text x={x(b.index) + 2} y={HEIGHT - 8}>{b.name}</text>
          </g>
        ))}
        {ordered.map((s) => (
          <polyline key={s.id} points={s.values.map((v, i) => `${x(i)},${y(v)}`).join(' ')} fill="none" stroke={s.color} strokeWidth={s.emphasis ? 2 : 1.5} strokeLinejoin="round" strokeLinecap="round" />
        ))}
        {ends.map((e) => (
          <g key={e.id}>
            <circle cx={x(labels.length - 1)} cy={y(e.values[e.values.length - 1])} r={4} fill={e.color} stroke="var(--paper-raised)" strokeWidth={2} />
            <text className="chart__end" x={x(labels.length - 1) + 10} y={e.at + 4}>
              {e.name.length > 12 ? `${e.name.slice(0, 11)}…` : e.name} {e.values[e.values.length - 1]}
            </text>
          </g>
        ))}
        {hover !== null && (
          <g>
            <line x1={x(hover)} x2={x(hover)} y1={PAD.top} y2={PAD.top + innerH} stroke="var(--ink)" />
            {series.filter((s) => s.emphasis).map((s) => (
              <circle key={s.id} cx={x(hover)} cy={y(s.values[hover])} r={4} fill={s.color} stroke="var(--paper-raised)" strokeWidth={2} />
            ))}
          </g>
        )}
      </svg>
      {hover !== null && (
        <div className="chart__tip" role="status" style={{ left: Math.min(x(hover) + 12, width - 170) }}>
          <strong>{labels[hover]}</strong>
          {series
            .filter((s) => s.emphasis)
            .map((s) => ({ ...s, v: s.values[hover] }))
            .sort((a, b) => b.v - a.v)
            .map((s) => (
              <span key={s.id}>
                <i style={{ background: s.color }} />
                {s.name}
                <b className="num">{s.v}</b>
              </span>
            ))}
        </div>
      )}
    </div>
  )
}
