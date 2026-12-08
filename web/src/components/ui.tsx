import { useEffect, useId, useRef, useState } from 'react'
import type { ButtonHTMLAttributes, ReactNode } from 'react'
import { QRCodeSVG } from 'qrcode.react'
import { Link } from 'react-router'
import type { Connection, Participant } from '../domain/types'
import type { Standing } from '../domain/types'
import { Icon } from './Icon'
import type { IconName } from './Icon'

export function Brand({ to = '/', size }: { to?: string | null; size?: number | string }) {
  const body = (
    <>
      <svg viewBox="0 0 32 32" aria-hidden="true">
        <path d="M6 20a10 10 0 0 1 20 0z" fill="var(--go)" stroke="currentColor" strokeWidth="2.400" />
        <rect x="2" y="23" width="28" height="5" rx="1" fill="currentColor" />
        <path d="M16 3v4M4.500 8l3 3M27.500 8l-3 3" stroke="currentColor" strokeWidth="2.400" />
      </svg>
      <span>LiveLight</span>
    </>
  )
  return to === null ? (
    <span className="brand" style={{ fontSize: size }}>{body}</span>
  ) : (
    <Link className="brand" to={to} style={{ fontSize: size }}>{body}</Link>
  )
}

export type Tone = 'off' | 'go' | 'hold' | 'stop' | 'ink'

/** The lamp bar. `progress` drains it, which makes it the countdown too. */
export function SignalBar({ tone, progress = 1, segments = 24, height }: { tone: Tone; progress?: number; segments?: number; height?: number | string }) {
  const lit = tone === 'off' ? 0 : Math.ceil(Math.max(0, Math.min(1, progress)) * segments)
  return (
    <div className="signal" data-tone={tone} style={{ height }} aria-hidden="true">
      {Array.from({ length: segments }, (_, i) => (
        <i key={i} data-lit={i < lit || undefined} />
      ))}
    </div>
  )
}

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'default' | 'primary' | 'go' | 'danger' | 'quiet'
  size?: 'sm' | 'md' | 'lg'
  icon?: IconName
  block?: boolean
}

export const buttonClass = ({ variant = 'default', size = 'md', block = false }: Pick<ButtonProps, 'variant' | 'size' | 'block'> = {}) =>
  ['btn', variant !== 'default' && `btn--${variant}`, size !== 'md' && `btn--${size}`, block && 'btn--block'].filter(Boolean).join(' ')

export function Button({ variant, size, icon, block, children, className = '', type = 'button', ...rest }: ButtonProps) {
  return (
    <button type={type} className={`${buttonClass({ variant, size, block })} ${className}`} {...rest}>
      {icon && <Icon name={icon} size={size === 'sm' ? 15 : 18} />}
      {children}
    </button>
  )
}

export function Key({ label, detail, hint, tone, lead, icon, ...rest }: ButtonHTMLAttributes<HTMLButtonElement> & {
  label: string
  detail?: string
  hint?: string
  tone?: 'go' | 'hold' | 'stop' | 'ink'
  lead?: boolean
  icon?: IconName
}) {
  return (
    <button type="button" className={`key${tone ? ` key--${tone}` : ''}${lead ? ' key--lead' : ''}`} aria-keyshortcuts={hint} data-key={hint} {...rest}>
      {icon && <Icon name={icon} />}
      {hint && <kbd aria-hidden="true">{hint}</kbd>}
      <span>{label}</span>
      {detail && <small>{detail}</small>}
    </button>
  )
}

export function Field({ label, hint, error, children }: { label: string; hint?: string; error?: string; children: (props: { id: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean }) => ReactNode }) {
  const id = useId()
  const describedBy = [hint && `${id}-hint`, error && `${id}-error`].filter(Boolean).join(' ') || undefined
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {hint && <span className="field__hint" id={`${id}-hint`}>{hint}</span>}
      {children({ id, 'aria-describedby': describedBy, 'aria-invalid': error ? true : undefined })}
      {error && (
        <span className="field__error" id={`${id}-error`} role="alert">
          <span className="sr-only">Error: </span>
          {error}
        </span>
      )}
    </div>
  )
}

export function Segmented<T extends string>({ label, options, value, onChange }: { label: string; options: { value: T; label: string }[]; value: T; onChange: (value: T) => void }) {
  const index = options.findIndex((o) => o.value === value)
  return (
    <div
      className="segmented"
      role="radiogroup"
      aria-label={label}
      onKeyDown={(e) => {
        const step = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0
        if (!step) return
        e.preventDefault()
        const next = (index + step + options.length) % options.length
        onChange(options[next].value)
        ;(e.currentTarget.children[next] as HTMLElement).focus()
      }}
    >
      {options.map((o, i) => (
        <button key={o.value} type="button" role="radio" aria-checked={o.value === value} tabIndex={i === Math.max(0, index) ? 0 : -1} onClick={() => onChange(o.value)}>
          {o.label}
        </button>
      ))}
    </div>
  )
}

export function Check({ label, hint, checked, onChange, disabled }: { label: string; hint?: string; checked: boolean; onChange: (checked: boolean) => void; disabled?: boolean }) {
  return (
    <label className="check">
      <input type="checkbox" checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)} />
      <span>
        {label}
        {hint && <span>{hint}</span>}
      </span>
    </label>
  )
}

export function Dialog({ title, open, onClose, wide, children }: { title: string; open: boolean; onClose: () => void; wide?: boolean; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  const id = useId()
  useEffect(() => {
    const el = ref.current
    if (!el) return
    if (open && !el.open) el.showModal()
    if (!open && el.open) el.close()
  }, [open])
  return (
    <dialog ref={ref} className={`dialog${wide ? ' dialog--wide' : ''}`} aria-labelledby={id} onClose={onClose} onClick={(e) => e.target === ref.current && onClose()}>
      {open && (
        <div>
          <div className="dialog__head">
            <h2 id={id}>{title}</h2>
            <Button variant="quiet" size="sm" icon="cross" onClick={onClose} aria-label="Close" />
          </div>
          <div className="dialog__body">{children}</div>
        </div>
      )}
    </dialog>
  )
}

export function Notice({ tone, title, children, actions, role }: { tone?: 'stop' | 'hold' | 'go'; title: string; children?: ReactNode; actions?: ReactNode; role?: 'alert' | 'status' }) {
  return (
    <div className="notice" data-tone={tone} role={role}>
      <Icon name={tone === 'go' ? 'check' : tone ? 'alert' : 'info'} />
      <div>
        <strong>{title}</strong>
        {children && <div className="small">{children}</div>}
      </div>
      {actions && <div className="notice__actions">{actions}</div>}
    </div>
  )
}

export function Empty({ title, children, actions }: { title: string; children: ReactNode; actions?: ReactNode }) {
  return (
    <div className="empty">
      <h3>{title}</h3>
      <p>{children}</p>
      {actions && <div className="row">{actions}</div>}
    </div>
  )
}

export function Status({ tone, children }: { tone: 'ok' | 'ready' | 'warn' | 'bad' | 'wait' | 'idle'; children: ReactNode }) {
  return (
    <span className="status" data-tone={tone}>
      <span className="status__dot" />
      {children}
    </span>
  )
}

export function ParticipantStatusLabel({ participant }: { participant: Participant }) {
  if (participant.status === 'pending') return <Status tone="wait">Awaiting approval</Status>
  if (participant.status === 'suspended') return <Status tone="bad">Suspended</Status>
  if (participant.status === 'removed') return <Status tone="idle">Removed</Status>
  return <ConnectionLabel connection={participant.connection} ready={participant.ready} />
}

export function ConnectionLabel({ connection, ready }: { connection: Connection; ready?: boolean }) {
  if (connection === 'reconnecting') return <Status tone="warn">Reconnecting</Status>
  if (connection === 'disconnected') return <Status tone="bad">Disconnected</Status>
  return ready ? <Status tone="ready">Ready</Status> : <Status tone="ok">Connected</Status>
}

export function StandingsList({ rows, unit, highlight, cut, limit }: { rows: Standing[]; unit?: 'team'; highlight?: string | null; cut?: number; limit?: number }) {
  const shown = limit ? rows.slice(0, limit) : rows
  // Before any point is scored, "everyone is joint first" is noise.
  const unranked = rows.every((r) => r.score === 0)
  return (
    <ol className="standings">
      {shown.map((row, i) => (
        <li key={row.contestantId} data-me={row.contestantId === highlight || undefined} data-cut={(!!cut && i === cut - 1 && rows.length > cut) || undefined}>
          <span className="standings__rank">{unranked ? '–' : `${row.tied ? '=' : ''}${row.rank}`}</span>
          <span className="standings__name">
            {row.name}
            {unit === 'team' && <small>{row.members} {row.members === 1 ? 'player' : 'players'}</small>}
          </span>
          <span className="standings__score">{row.score}</span>
        </li>
      ))}
    </ol>
  )
}

export function CopyButton({ text, label, size = 'sm' }: { text: string; label: string; size?: 'sm' | 'md' }) {
  const [state, setState] = useState<'idle' | 'copied' | 'failed'>('idle')
  useEffect(() => {
    if (state === 'idle') return
    const t = setTimeout(() => setState('idle'), 1800)
    return () => clearTimeout(t)
  }, [state])
  return (
    <Button
      size={size}
      icon={state === 'copied' ? 'check' : 'copy'}
      onClick={() => {
        // Clipboard is unavailable outside secure contexts.
        if (!navigator.clipboard) return setState('failed')
        navigator.clipboard.writeText(text).then(() => setState('copied'), () => setState('failed'))
      }}
    >
      {state === 'copied' ? 'Copied' : state === 'failed' ? 'Select and copy by hand' : label}
    </Button>
  )
}

/** A link that is shown once. The clipboard needs HTTPS, so the text can also be selected by hand. */
export const OneTimeLink = ({ url, label }: { url: string; label: string }) => (
  <span className="row">
    <input className="input input--sm grow" readOnly aria-label="Link" value={url} onFocus={(e) => e.target.select()} />
    <CopyButton text={url} label={label} />
  </span>
)

export const joinUrl = (code: string) => `${location.origin}/join/${code}`

export function Qr({ code, size }: { code: string; size?: number | string }) {
  return (
    <span className="qr" style={{ width: size }} role="img" aria-label={`QR code to join ${code}`}>
      <QRCodeSVG value={joinUrl(code)} size={256} level="M" />
    </span>
  )
}
