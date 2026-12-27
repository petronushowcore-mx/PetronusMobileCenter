import { useEffect, useId, useRef, useState } from 'react'
import { Check, Mic, PencilLine, Square } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import { withDeadline } from '@/recognition/deadline'
import { parseMealCorrections, type MealCorrectionPreview } from '@/recognition/mealCorrections'
import { cleanTranscript, MAX_DICTATION_LENGTH, recordMealSpeech, type MealDictation, type MealTranscriber } from '@/recognition/mealSpeech'
import type { MealItem } from '@/types/nutrition'

type Stage = 'idle' | 'opening' | 'recording' | 'transcribing' | 'ready' | 'empty' | 'failed'

export default function MealCorrectionPanel({
  items,
  pendingNames,
  dictate,
  transcribe,
  onApply,
}: {
  items: readonly MealItem[]
  pendingNames?: readonly string[]
  dictate?: MealDictation
  transcribe?: MealTranscriber
  onApply: (preview: MealCorrectionPreview) => void
}) {
  const { t, locale, amount } = useI18n()
  const inputId = useId()
  const [open, setOpen] = useState(false)
  const [text, setText] = useState('')
  const [stage, setStage] = useState<Stage>('idle')
  const [reviewed, setReviewed] = useState<{ items: typeof items; pending: typeof pendingNames; preview: MealCorrectionPreview } | null>(null)
  const active = useRef<AbortController | null>(null)
  const stopCapture = useRef<(() => void) | null>(null)
  const canRecord = Boolean(dictate || (transcribe && typeof MediaRecorder !== 'undefined' && navigator.mediaDevices?.getUserMedia))
  const busy = stage === 'opening' || stage === 'recording' || stage === 'transcribing'

  useEffect(() => () => active.current?.abort(), [])

  const record = async () => {
    if (!canRecord || active.current) return
    const controller = new AbortController()
    active.current = controller
    const isCurrent = () => active.current === controller && !controller.signal.aborted
    setStage('opening')
    try {
      const deadline = {
        signal: controller.signal,
        timeoutMs: 65_000,
        onTimeout: () => new Error('Dictation timed out'),
      }
      let result: string | null
      if (dictate) {
        result = await withDeadline((signal) => dictate({ locale, signal }), deadline)
      } else if (transcribe) {
        const audio = await recordMealSpeech(controller.signal, (stop) => {
          stopCapture.current = stop
          setStage('recording')
        })
        if (!isCurrent()) return
        stopCapture.current = null
        setStage('transcribing')
        result = await withDeadline((signal) => transcribe(audio, locale, signal), deadline)
      } else return
      if (!isCurrent()) return
      if (result === null) {
        setStage('idle')
        return
      }
      const transcript = cleanTranscript(result)
      if (transcript) {
        setText(transcript)
        setReviewed({ items, pending: pendingNames, preview: parseMealCorrections(transcript, items, pendingNames, locale) })
      }
      setStage(transcript ? 'ready' : 'empty')
    } catch {
      if (isCurrent()) setStage('failed')
    } finally {
      if (active.current === controller) {
        stopCapture.current = null
        active.current = null
      }
    }
  }

  const close = () => {
    active.current?.abort()
    active.current = null
    stopCapture.current = null
    setStage('idle')
    setOpen(false)
  }

  const preview = reviewed?.items === items && reviewed.pending === pendingNames ? reviewed.preview : null
  const showApply = preview && preview.changes.length > 0 && !preview.unresolved.length

  if (!open) return (
    <div className="meal-correction-open">
      {canRecord && <button type="button" className="button button-outline" onClick={() => { setOpen(true); void record() }} data-testid="meal-dictate-start">
        <Mic size={17} /> {t('correction.openVoice')}
      </button>}
      <button type="button" className="button button-outline" onClick={() => setOpen(true)} data-testid="meal-correction-open">
        <PencilLine size={17} /> {t(items.length || pendingNames?.length ? 'correction.openEdit' : 'correction.openText')}
      </button>
    </div>
  )

  return (
    <section className="meal-correction" aria-labelledby={inputId + '-title'}>
      <div className="meal-correction-title">
        <strong id={inputId + '-title'}>{t('correction.title')}</strong>
        <button type="button" className="button button-ghost" onClick={close}>{t('correction.close')}</button>
      </div>
      {canRecord && (
        <button type="button" className="button button-outline" onClick={() => stage === 'recording' ? stopCapture.current?.() : void record()} disabled={stage === 'opening' || stage === 'transcribing'} data-testid="meal-dictate">
          {stage === 'recording' ? <Square size={16} /> : <Mic size={16} />} {t(stage === 'recording' ? 'correction.stop' : 'correction.record')}
        </button>
      )}
      <p className="meal-correction-status" role="status">{stage === 'idle' ? t(canRecord ? 'correction.localVoice' : 'correction.textAvailable') : t(`correction.status.${stage}`)}</p>
      <label className="field-group">
        <span>{t('correction.transcript')}</span>
        <textarea id={inputId} className="text-input" rows={3} maxLength={MAX_DICTATION_LENGTH} disabled={busy} value={text} placeholder={t('correction.example')} onChange={(event) => { setText(event.target.value); setReviewed(null); setStage('idle') }} data-testid="meal-correction-text" />
      </label>
      <button type="button" className="button button-outline" disabled={busy || !text.trim()} onClick={() => setReviewed({ items, pending: pendingNames, preview: parseMealCorrections(text, items, pendingNames, locale) })} data-testid="meal-correction-preview">{t('correction.preview')}</button>
      {preview && (
        <div className="meal-correction-preview" data-testid="meal-correction-changes">
          {preview.changes.length > 0 && <ul>
            {preview.changes.map((change, index) => {
              const params = { name: change.name, grams: amount(change.grams ?? 0) }
              return <li key={index}>
                {t(`correction.change.${change.kind}`, params)}
                {change.conversion && <> · {t('correction.converted', { ml: amount(change.conversion.milliliters) })}</>}
              </li>
            })}
          </ul>}
          {preview.unresolved.length > 0 && <p role="alert" data-testid="meal-correction-unresolved">{t('correction.unresolved', { text: preview.unresolved.join(' · ') })}</p>}
          {!preview.changes.length && !preview.unresolved.length && <p role="status">{t('correction.noChange')}</p>}
          {showApply && <button type="button" className="button button-primary" disabled={busy} onClick={() => { onApply(preview); setText(''); setReviewed(null); close() }} data-testid="meal-correction-apply"><Check size={16} /> {t('correction.apply')}</button>}
        </div>
      )}
    </section>
  )
}
