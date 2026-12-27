import { Component, type ErrorInfo, type ReactNode } from 'react'

export default class AppErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('Plate interface error', error, info.componentStack)
  }

  render() {
    if (this.state.failed) {
      return (
        <main className="recovery-screen">
          <section className="recovery-panel" role="alert">
            <span className="overline">INTERFACE ERROR</span>
            <h1>This page stopped working</h1>
            <p>Your local data is safe. Refresh the page to reopen your diary.</p>
            <button className="button button-primary" onClick={() => window.location.reload()}>Refresh page</button>
          </section>
        </main>
      )
    }
    return this.props.children
  }
}
