/** Signing in, registering and managing an organiser account. Players never come here. */
import { useEffect, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Link, Navigate, useLocation, useNavigate, useParams } from 'react-router'
import { Shell, useTitle } from '../../app/Shell'
import { useToast } from '../../components/Toasts'
import { Button, buttonClass, Field, Notice } from '../../components/ui'
import { describeRejection, rejection } from '../../domain/messages'
import type { Failure } from '../../services/competitionService'
import '../workspace/workspace.css'
import { refreshAccount, request, useAccount, useAccountFailed } from '../../services/live/api'

function Text({ label, value, onChange, hint, type = 'text', autoComplete }: { label: string; value: string; onChange: (v: string) => void; hint?: string; type?: string; autoComplete?: string }) {
  return (
    <Field label={label} hint={hint}>
      {(p) => <input {...p} className="input" type={type} value={value} required maxLength={254} autoComplete={autoComplete} onChange={(e) => onChange(e.target.value)} />}
    </Field>
  )
}

/** A form that posts and shows what went wrong. Nothing typed is lost on failure. */
export function PostForm({ path, body, submit, variant = 'go', onDone, children }: { path: string; body: object; submit: string; variant?: 'go' | 'primary' | 'danger'; onDone: () => void; children: ReactNode }) {
  const [failure, setFailure] = useState<Failure | null>(null)
  const [busy, setBusy] = useState(false)
  const send = async (e: FormEvent) => {
    e.preventDefault()
    setBusy(true)
    const result = await request('POST', path, body)
    setBusy(false)
    setFailure(result.ok ? null : result)
    if (!result.ok) return
    await refreshAccount()
    onDone()
  }
  return (
    <form className="stack" onSubmit={send}>
      {failure && <Notice tone="stop" role="alert" title={failure.detail ?? rejection(failure.code).title}>{rejection(failure.code).next}</Notice>}
      {children}
      <div>
        <Button type="submit" variant={variant} disabled={busy}>{busy ? 'One moment…' : submit}</Button>
      </div>
    </form>
  )
}

/** While the server has not yet said who is signed in. */
export function AccountPending() {
  const failed = useAccountFailed()
  return (
    <Shell narrow>
      {failed ? (
        <Notice tone="stop" role="alert" title={rejection('SERVICE_UNAVAILABLE').title} actions={<Button size="sm" onClick={() => void refreshAccount()}>Try again</Button>}>Check your connection.</Notice>
      ) : (
        <p role="status">Loading…</p>
      )}
    </Shell>
  )
}

const PASSWORD_HINT = 'At least 10 characters. A few unrelated words work well.'

/** `/account/register#code`, `/account/reset#code` and `/account/admin-setup`. The code never reaches a server log. */
export function AccountPage() {
  const section = useParams().section ?? ''
  const account = useAccount()
  const navigate = useNavigate()
  const { state, hash } = useLocation() as { state: { from?: string } | null; hash: string }
  const [code, setCode] = useState(hash.slice(1))
  const [email, setEmail] = useState('')
  const [name, setName] = useState('')
  const [password, setPassword] = useState('')
  useTitle(section === 'register' ? 'Create an account' : account?.me ? 'Your account' : 'Sign in')
  useEffect(() => {
    if (location.hash) history.replaceState(history.state, '', location.pathname)
  }, [])
  // Only ever a path inside this app: it comes from our own links, not from the address.
  const done = () => void navigate(state?.from ?? '/workspace', { replace: true })

  if (!account) return <AccountPending />
  if (section === 'reset')
    return (
      <Shell narrow className="account">
        <h1>Choose a new password</h1>
        <PostForm path="/account/password-reset" body={{ code, password }} submit="Save and sign in" onDone={done}>
          <Text label="Reset code" value={code} onChange={setCode} autoComplete="off" />
          <Text label="New password" type="password" value={password} onChange={setPassword} hint={PASSWORD_HINT} autoComplete="new-password" />
        </PostForm>
      </Shell>
    )
  if (account.me) return section ? <Navigate to="/account" replace /> : <Manage />

  if (section === 'register' || section === 'admin-setup') {
    const admin = section === 'admin-setup'
    if (!admin && account.registration === 'closed')
      return <Shell narrow className="account"><h1>New accounts are closed</h1><p>You can still play with a room code.</p></Shell>
    return (
      <Shell narrow className="account">
        <h1>{admin ? 'Set up the first administrator' : 'Create an account'}</h1>
        <p className="muted">{admin ? 'Needs the setup code from the server’s settings. It works once.' : 'For organisers. Players never need one.'}</p>
        <PostForm path={admin ? '/account/admin-setup' : '/account'} body={{ email, name, password, code: code || null }} submit="Create account" onDone={admin ? () => void navigate('/admin') : done}>
          {(admin || account.registration === 'invite') && <Text label={admin ? 'Setup code' : 'Invitation code'} value={code} onChange={setCode} autoComplete="off" hint={admin ? undefined : 'From whoever runs this LiveLight.'} />}
          <Text label="Email" type="email" value={email} onChange={setEmail} autoComplete="username" hint="Only used to sign in. LiveLight sends no email." />
          <Text label="Your name" value={name} onChange={setName} autoComplete="name" />
          <Text label="Password" type="password" value={password} onChange={setPassword} hint={PASSWORD_HINT} autoComplete="new-password" />
        </PostForm>
        <p className="small muted">Have an account? <Link to="/account" state={state}>Sign in</Link>. <Link to="/privacy">What we keep</Link></p>
      </Shell>
    )
  }
  return (
    <Shell narrow className="account">
      <h1>Sign in</h1>
      <PostForm path="/account/sign-in" body={{ email, password }} submit="Sign in" onDone={done}>
        <Text label="Email" type="email" value={email} onChange={setEmail} autoComplete="username" />
        <Text label="Password" type="password" value={password} onChange={setPassword} autoComplete="current-password" />
      </PostForm>
      <p className="small muted">
        {account.registration !== 'closed' && <><Link to="/account/register" state={state}>Create an account</Link>. </>}
        Forgotten your password? Ask whoever runs this LiveLight for a <Link to="/account/reset">reset code</Link>.
      </p>
    </Shell>
  )
}

function Manage() {
  const account = useAccount()!
  const navigate = useNavigate()
  const toast = useToast()
  const [current, setCurrent] = useState('')
  const [password, setPassword] = useState('')
  const [confirm, setConfirm] = useState('')
  return (
    <Shell narrow className="account">
      <h1>{account.me!.name}</h1>
      <p className="muted">{account.me!.email}</p>
      <div className="row row--wrap">
        <Link className={buttonClass({ variant: 'primary' })} to="/workspace">Your events</Link>
        {account.me!.admin && <Link className={buttonClass()} to="/admin">Platform console</Link>}
        <Button
          onClick={async () => {
            const result = await request('POST', '/account/sign-out')
            await refreshAccount()
            if (result.ok) void navigate('/')
            else toast({ tone: 'stop', title: 'You’re still signed in', text: describeRejection(result.code) })
          }}
        >
          Sign out
        </Button>
      </div>
      <p className="small muted">Signing out also closes any event you have open in this browser. The event itself carries on.</p>
      <section className="section">
        <h2>Change password</h2>
        <PostForm path="/account/password" body={{ current, password }} submit="Change password" variant="primary" onDone={() => { setCurrent(''); setPassword(''); toast({ tone: 'go', title: 'Password changed', text: 'Other devices are signed out. Open running events again from Your events.' }) }}>
          <Text label="Current password" type="password" value={current} onChange={setCurrent} autoComplete="current-password" />
          <Text label="New password" type="password" value={password} onChange={setPassword} hint={PASSWORD_HINT} autoComplete="new-password" />
        </PostForm>
      </section>
      {!account.me!.admin && (
        <details className="section">
          <summary>Delete account</summary>
          <p>This deletes your account, every event in it and all templates. It can’t be undone.</p>
          <PostForm path="/account/deletion" body={{ password: confirm }} submit="Delete everything" variant="danger" onDone={() => void navigate('/')}>
            <Text label="Password" type="password" value={confirm} onChange={setConfirm} autoComplete="current-password" />
          </PostForm>
        </details>
      )}
    </Shell>
  )
}
