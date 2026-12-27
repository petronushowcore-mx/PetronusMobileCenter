import { useState } from 'react'
import { AlertTriangle, Download, RotateCcw } from 'lucide-react'

export default function RecoveryScreen({ message, rawBackup, onReset }: {
  message: string
  rawBackup?: string
  onReset?: () => void
}) {
  const [confirming, setConfirming] = useState(false)

  const downloadBackup = () => {
    if (!rawBackup) return
    const url = URL.createObjectURL(new Blob([rawBackup], { type: 'application/json;charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = 'plate-storage-backup.json'
    link.click()
    URL.revokeObjectURL(url)
  }

  return (
    <main className="recovery-screen">
      <section className="recovery-panel" role="alert">
        <AlertTriangle size={34} />
        <span className="overline">DATA RECOVERY</span>
        <h1>Could not open your diary</h1>
        <p>{message}</p>
        {rawBackup && <p>The copy includes diary entries and targets. Photos stored separately are excluded.</p>}
        {rawBackup && <button className="button button-outline" onClick={downloadBackup}><Download size={18} /> Download original copy</button>}
        {!onReset ? (
          <button className="button button-outline" onClick={() => window.location.reload()}><RotateCcw size={18} /> Refresh page</button>
        ) : !confirming ? (
          <button className="button button-danger" onClick={() => setConfirming(true)}><RotateCcw size={18} /> Start with an empty diary</button>
        ) : (
          <div className="recovery-confirm">
            <strong>Delete all entries, targets and photos in this app?</strong>
            <p>This cannot be undone. Download a copy first if available.</p>
            <div><button className="button button-outline" onClick={() => setConfirming(false)}>Cancel</button><button className="button button-danger" onClick={onReset}>Delete data</button></div>
          </div>
        )}
      </section>
    </main>
  )
}
