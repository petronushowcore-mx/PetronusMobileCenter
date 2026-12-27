import { Component, type ErrorInfo, type ReactNode } from 'react'
import { AlertCircle } from 'lucide-react'
import { I18nContext, type I18n } from '@/i18n/context'

type State = { error: Error | null }

/** Last line of defence: a render error shows a recoverable screen instead of a blank page. Data is not touched. */
export default class ErrorBoundary extends Component<{ children: ReactNode; onReset?: () => void }, State> {
  static contextType = I18nContext
  declare context: I18n
  state: State = { error: null }

  static getDerivedStateFromError(error: Error): State {
    return { error }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('plate: render error', error, info.componentStack)
  }

  render() {
    if (!this.state.error) return this.props.children
    const { t } = this.context
    return (
      <main className="page-shell crash-screen" role="alert">
        <AlertCircle size={34} />
        <h1>{t('crash.title')}</h1>
        <p>{t('crash.body')}</p>
        <div className="crash-actions">
          <button className="button button-primary" onClick={() => { this.setState({ error: null }); this.props.onReset?.() }}>{t('crash.retry')}</button>
          <button className="button button-outline" onClick={() => window.location.reload()}>{t('crash.reload')}</button>
        </div>
      </main>
    )
  }
}
