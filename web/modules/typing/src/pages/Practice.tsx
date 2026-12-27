import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ArrowLeft, ArrowRight, Check, Clock3, RotateCcw, Sparkles, Target, X } from 'lucide-react'
import { Link, useNavigate, useParams } from 'react-router'
import { toast } from 'sonner'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { TypingText } from '@/components/TypingText'
import { VirtualKeyboard } from '@/components/VirtualKeyboard'
import { generateAdaptiveText, generateLessonText, lessons, lessonsFor } from '@/data/lessons'
import { useAppState } from '@/hooks/useAppState'
import { useTypingEngine } from '@/hooks/useTypingEngine'
import type { SessionResult } from '@/types'

function playErrorTone() {
  try {
    const Audio = window.AudioContext || (window as typeof window & { webkitAudioContext: typeof AudioContext }).webkitAudioContext
    const context = new Audio()
    const oscillator = context.createOscillator()
    const gain = context.createGain()
    oscillator.frequency.value = 150
    gain.gain.setValueAtTime(0.035, context.currentTime)
    gain.gain.exponentialRampToValueAtTime(0.001, context.currentTime + 0.08)
    oscillator.connect(gain); gain.connect(context.destination)
    oscillator.start(); oscillator.stop(context.currentTime + 0.08)
    oscillator.onended = () => void context.close()
  } catch { /* Sound is optional. */ }
}

export default function Practice() {
  const { lessonId = 'adaptive' } = useParams()
  const navigate = useNavigate()
  const { state, recordSession } = useAppState()
  const adaptive = lessonId === 'adaptive'
  const lesson = lessons.find((item) => item.id === lessonId)
  const [adaptiveText] = useState(() => generateAdaptiveText(state.settings.layout, state.sessions, state.settings.lessonLength))
  const text = useMemo(() => lesson ? generateLessonText(lesson, state.settings.lessonLength) : adaptiveText.text, [lesson, adaptiveText, state.settings.lessonLength])
  const [savedResult, setSavedResult] = useState<SessionResult | null>(null)
  const [saving, setSaving] = useState(false)
  const previousErrors = useRef(0)

  const onComplete = useCallback(async (session: SessionResult) => {
    setSaving(true)
    const unlocked = await recordSession(session)
    setSavedResult(session)
    setSaving(false)
    unlocked.forEach((achievement) => toast.success(`Achievement unlocked — ${achievement.title}`))
  }, [recordSession])

  const engine = useTypingEngine({
    text,
    mode: adaptive ? 'adaptive' : 'lesson',
    layout: lesson?.layout ?? state.settings.layout,
    lesson,
    onComplete,
  })

  useEffect(() => {
    if (state.settings.sound && engine.snapshot.errors > previousErrors.current) playErrorTone()
    previousErrors.current = engine.snapshot.errors
  }, [engine.snapshot.errors, state.settings.sound])

  if (!adaptive && !lesson) return <div className="page"><div className="empty-state"><h1>Lesson not found</h1><Link className="button primary" to="/lessons">Back to lessons</Link></div></div>

  const title = adaptive ? 'Adaptive practice' : lesson!.title
  const subtitle = adaptive ? (adaptiveText.keys.length ? `Focus on ${adaptiveText.keys.join(', ')}` : adaptiveText.difficulty) : lesson!.subtitle
  const progress = Math.round((engine.snapshot.cursor / text.length) * 100)
  const next = lesson ? lessonsFor(lesson.layout)[lesson.level] : null
  const passed = savedResult && lesson ? savedResult.accuracy >= lesson.minAccuracy && savedResult.wpm >= lesson.targetWpm : false

  const finish = () => {
    const value = engine.finish()
    if (!value) toast.info('Type at least five correct characters to save this attempt')
  }

  return (
    <div className="practice-page">
      <header className="practice-header">
        <Link to={adaptive ? '/lessons' : '/lessons'} className="icon-button" aria-label="Exit practice"><ArrowLeft size={20} /></Link>
        <div><span>{adaptive ? 'Custom text' : `Lesson ${lesson!.level} · ${lesson!.layout.toUpperCase()}`}</span><h1>{title}</h1><p>{subtitle}</p></div>
        <div className="practice-controls"><button className="button ghost" onClick={engine.restart}><RotateCcw size={17} />Restart</button><button className="button ghost" onClick={finish}>Finish</button></div>
      </header>
      <div className="practice-progress"><i style={{ width: `${progress}%` }} /></div>

      <section className="practice-live-stats" aria-live="polite">
        <div><span>Speed</span><strong>{engine.liveWpm}<small>wpm</small></strong></div>
        <div><span>Accuracy</span><strong>{engine.liveAccuracy}<small>%</small></strong></div>
        <div><span>Error-free streak</span><strong>{engine.snapshot.streak}<small>characters</small></strong></div>
        <div><span>Errors</span><strong>{engine.snapshot.errors}</strong></div>
      </section>

      <section className={`typing-stage ${engine.snapshot.started ? 'started' : ''}`} tabIndex={0} aria-label="Typing area. Start typing to begin">
        {!engine.snapshot.started && <div className="start-hint"><Sparkles size={17} />The timer starts with your first keystroke</div>}
        <TypingText text={text} cursor={engine.snapshot.cursor} errorPositions={engine.errorPositions} lastError={engine.snapshot.lastError} />
        {engine.snapshot.lastError && <div className="error-feedback"><X size={16} />You pressed “{engine.snapshot.lastError.actual === ' ' ? 'space' : engine.snapshot.lastError.actual}”. Try the highlighted key.</div>}
      </section>

      {state.settings.showKeyboard && <VirtualKeyboard layout={lesson?.layout ?? state.settings.layout} nextKey={text[engine.snapshot.cursor] ?? ''} pressedKey={engine.snapshot.lastPressed} />}

      <Dialog open={Boolean(savedResult)} onOpenChange={(open) => { if (!open) navigate('/lessons') }}>
        <DialogContent className="result-dialog" showCloseButton={false}>
          <DialogHeader>
            <div className={`result-mark ${passed || adaptive ? 'success' : ''}`}>{passed || adaptive ? <Check size={30} /> : <Target size={30} />}</div>
            <DialogTitle>{adaptive ? 'Session saved' : passed ? 'Lesson complete!' : 'Good effort'}</DialogTitle>
            <DialogDescription>{adaptive ? 'Your next text will use these results.' : passed ? 'You reached both the speed and accuracy targets.' : `To unlock the next lesson, reach ${lesson?.targetWpm} wpm and ${lesson?.minAccuracy}% accuracy.`}</DialogDescription>
          </DialogHeader>
          {savedResult && <div className="result-stats"><div><strong>{savedResult.wpm}</strong><span>words per minute</span></div><div><strong>{savedResult.accuracy}%</strong><span>accuracy</span></div><div><strong>{savedResult.bestStreak}</strong><span>best streak</span></div><div><strong>{Math.round(savedResult.activeMs / 6000) / 10}</strong><span>minutes of practice</span></div></div>}
          <div className="result-insight"><Clock3 size={17} /><span>{savedResult?.errors ? `${savedResult.errors} errors · 95th percentile delay ${savedResult.p95LatencyMs} ms` : 'No mistakes. Great control!'}</span></div>
          <div className="dialog-actions"><button className="button ghost" onClick={() => { setSavedResult(null); engine.restart() }}><RotateCcw size={17} />Try again</button>{passed && next ? <button className="button primary" onClick={() => navigate(`/practice/${next.id}`)}>Next lesson <ArrowRight size={18} /></button> : <button className="button primary" onClick={() => navigate('/lessons')}>Back to lessons <ArrowRight size={18} /></button>}</div>
          {saving && <span className="saving-label">Saving results…</span>}
        </DialogContent>
      </Dialog>
    </div>
  )
}
