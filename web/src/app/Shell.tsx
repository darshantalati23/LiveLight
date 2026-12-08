/** Light page chrome for the public and organiser pages. Live roles don't use it. */
import { useEffect } from 'react'
import type { ReactNode } from 'react'
import { Link, NavLink } from 'react-router'
import { Brand, buttonClass, Empty } from '../components/ui'
import { useAccount } from '../services/live/api'
import { isDemo } from '../services/mode'
import type { Link as LiveLink } from '../services/competitionService'

export function useTitle(title: string) {
  useEffect(() => {
    document.title = title ? `${title} · LiveLight` : 'LiveLight'
  }, [title])
}

export function Shell({ children, narrow, className = '' }: { children: ReactNode; narrow?: boolean; className?: string }) {
  const account = useAccount()
  return (
    <>
      <header className="topbar">
        <Brand size={20} />
        <nav aria-label="Main">
          <NavLink to="/create">Create</NavLink>
          <NavLink to="/workspace">Your events</NavLink>
          <NavLink to="/practice">Practice</NavLink>
          {!isDemo && <NavLink to="/account">{account?.me ? 'Account' : 'Sign in'}</NavLink>}
        </nav>
      </header>
      <main className={`page${narrow ? ' page--narrow' : ''} ${className}`}>{children}</main>
    </>
  )
}

export function Missing({ title, children }: { title: string; children: ReactNode }) {
  useTitle(title)
  return (
    <Shell narrow>
      <Empty
        title={title}
        actions={
          <>
            <Link className={buttonClass({ variant: 'primary' })} to="/">Enter a room code</Link>
            <Link className={buttonClass()} to="/workspace">Your events</Link>
          </>
        }
      >
        {children}
      </Empty>
    </Shell>
  )
}

/** Shown until the server has sent the room for the first time. */
export function Connecting({ link }: { link: LiveLink }) {
  return (
    <Shell narrow>
      <p role="status">{link === 'offline' ? 'Can’t reach LiveLight. Trying again…' : 'Connecting…'}</p>
    </Shell>
  )
}

export const NotFoundPage = () => <Missing title="There’s nothing at this address">The link may be mistyped, or the event it pointed to is no longer kept.</Missing>
