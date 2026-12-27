import { useEffect, useState } from 'react'
import { AlertDialog, AlertDialogAction, AlertDialogCancel, AlertDialogContent, AlertDialogDescription, AlertDialogFooter, AlertDialogHeader, AlertDialogTitle, AlertDialogTrigger } from '@/components/ui/alert-dialog'
import { Monitor, RotateCcw, Settings2, Volume2 } from 'lucide-react'
import { toast } from 'sonner'
import { useAppState } from '@/hooks/useAppState'
import { getDesktopInfo } from '@/lib/storage'
import type { DesktopInfo } from '@/types'

export default function Settings() {
  const { state, updateSettings, resetProgress } = useAppState()
  const [info, setInfo] = useState<DesktopInfo | null>(null)
  useEffect(() => { getDesktopInfo().then(setInfo) }, [])
  return (
    <div className="page settings-page">
      <header className="page-header"><div><span className="section-tag">Preferences</span><h1>Settings</h1><p>Changes are saved locally and apply to your next session.</p></div><Settings2 size={32} /></header>
      <section className="settings-list">
        <article className="setting-row"><div><h2>Text length</h2><p>About 80 characters for short, 150 for standard and 230 for long.</p></div><div className="segmented">{(['short', 'normal', 'long'] as const).map((value) => <button key={value} className={state.settings.lessonLength === value ? 'selected' : ''} onClick={() => void updateSettings({ lessonLength: value })}>{{ short: 'Short', normal: 'Standard', long: 'Long' }[value]}</button>)}</div></article>
        <article className="setting-row"><div><h2>On-screen keyboard</h2><p>Highlight the next key and show which finger to use.</p></div><button role="switch" aria-checked={state.settings.showKeyboard} className={`switch ${state.settings.showKeyboard ? 'on' : ''}`} onClick={() => void updateSettings({ showKeyboard: !state.settings.showKeyboard })}><i /><span>{state.settings.showKeyboard ? 'On' : 'Off'}</span></button></article>
        <article className="setting-row"><div><h2>Error sound</h2><p>Play a short, quiet tone on mistakes.</p></div><button role="switch" aria-checked={state.settings.sound} className={`switch ${state.settings.sound ? 'on' : ''}`} onClick={() => void updateSettings({ sound: !state.settings.sound })}><Volume2 size={18} /><i /><span>{state.settings.sound ? 'On' : 'Off'}</span></button></article>
      </section>
      <section className="panel about-panel"><Monitor size={25} /><div><h2>Keys 0.1.0</h2><p>{info?.isDesktop ? `Desktop app · ${info.platform} ${info.arch} · Electron ${info.version}` : 'Progress is stored locally. You can export your history from Progress.'}</p></div></section>
      <section className="danger-zone"><div><h2>Reset progress</h2><p>Delete sessions, achievements and local logs. Keep your settings.</p></div><AlertDialog><AlertDialogTrigger asChild><button className="button danger"><RotateCcw size={17} />Reset data</button></AlertDialogTrigger><AlertDialogContent><AlertDialogHeader><AlertDialogTitle>Delete all progress?</AlertDialogTitle><AlertDialogDescription>This cannot be undone. Export your data from Progress first if you need it later.</AlertDialogDescription></AlertDialogHeader><AlertDialogFooter><AlertDialogCancel>Cancel</AlertDialogCancel><AlertDialogAction onClick={() => { void resetProgress().then(() => toast.success('Progress reset')) }}>Delete progress</AlertDialogAction></AlertDialogFooter></AlertDialogContent></AlertDialog></section>
    </div>
  )
}
