import App from '../App'
import AppErrorBoundary from '../components/AppErrorBoundary'

export default function Home() {
  return (
    <AppErrorBoundary>
      <App />
    </AppErrorBoundary>
  )
}
