import { Component } from 'react'
import type { ReactNode } from 'react'
import { Button, Empty } from '../components/ui'

/**
 * Without this, one failed page leaves a blank screen. The usual cause is an update:
 * a tab left open asks for a page file that the new version has replaced.
 */
export class ErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  override state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  override render() {
    if (!this.state.failed) return this.props.children
    return (
      <main className="page page--narrow">
        <Empty title="This page didn’t load" actions={<Button variant="primary" onClick={() => location.reload()}>Reload</Button>}>
          LiveLight may have been updated, or the connection dropped. Your event is safe on the server.
        </Empty>
      </main>
    )
  }
}
