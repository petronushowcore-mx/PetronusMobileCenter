import { useEffect, useRef, useState } from 'react'
import { Droplets, Mic, PencilLine, Plus, Scale, Trash2 } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import { recordedClock } from '@/lib/intakeTime'
import { parseCupMl, parseWaterMl, parseWaterSpeech } from '@/lib/waterSpeech'
import { parseWeightKg } from '@/storage/bodyStore'
import type { WaterIntake } from '@/types/nutrition'
import Modal from './Modal'

type WaterDraft = { ml: string; time: string; entry?: WaterIntake; transcript?: string }
const toolsLayout = { flexWrap: 'wrap', marginTop: 8 } as const
const formLayout = { display: 'grid', gap: 12 } as const

/** Water and body weight for one day. */
export default function BodyCard({
  water, waterGoal, weight, cupMl, entries, quickSave = true, onAddWater, onEditWater, onDeleteWater, onCupMl, onDictateWater, onWeight,
}: {
  water: number
  waterGoal: number
  weight?: number
  cupMl: number
  entries: WaterIntake[]
  quickSave?: boolean
  onAddWater: (ml: number, time?: string) => Promise<boolean>
  onEditWater: (entry: WaterIntake, ml: number, time: string) => Promise<boolean>
  onDeleteWater: (entry: WaterIntake) => void
  onCupMl: (ml: number) => void
  onDictateWater?: (signal: AbortSignal) => Promise<string | null>
  onWeight: (kg: number | null) => void
}) {
  const { t, amount } = useI18n()
  const [draft, setDraft] = useState<string | null>(null)
  const [error, setError] = useState(false)
  const [waterDraft, setWaterDraft] = useState<WaterDraft | null>(null)
  const [cupDraft, setCupDraft] = useState<string | null>(null)
  const [dictating, setDictating] = useState(false)
  const [dictationError, setDictationError] = useState(false)
  const [savingWater, setSavingWater] = useState(false)
  const savingWaterRef = useRef(false)
  const dictation = useRef<AbortController | null>(null)
  const halfCup = Math.round(cupMl / 2)
  const ml = parseWaterMl(waterDraft?.ml ?? '')
  const nextCup = parseCupMl(cupDraft ?? '')
  const time = waterDraft?.time ?? ''
  const requireTime = Boolean(waterDraft?.entry) || !quickSave
  const validTime = time ? /^(?:[01]\d|2[0-3]):[0-5]\d$/u.test(time) : !requireTime
  const activeEntries = entries.filter((entry) => !entry.deleted)
  const percent = waterGoal > 0 ? Math.min(100, Math.round(water / waterGoal * 100)) : 0

  useEffect(() => () => {
    const pending = dictation.current
    dictation.current = null
    pending?.abort()
  }, [])

  const openWaterEntry = (volume?: number, transcript?: string) => {
    setDictationError(false)
    setWaterDraft({ ml: volume === undefined ? '' : String(volume), time: '', transcript })
  }

  const quickAdd = (volume: number) => {
    if (quickSave) void onAddWater(volume)
    else openWaterEntry(volume)
  }

  const saveWaterEntry = async () => {
    if (!waterDraft || ml === null || !validTime || savingWaterRef.current) return
    savingWaterRef.current = true
    setSavingWater(true)
    try {
      const saved = waterDraft.entry
        ? await onEditWater(waterDraft.entry, ml, time)
        : await onAddWater(ml, time || undefined)
      if (saved) setWaterDraft((current) => current === waterDraft ? null : current)
    } finally {
      savingWaterRef.current = false
      setSavingWater(false)
    }
  }

  const cancelDictation = () => {
    const pending = dictation.current
    dictation.current = null
    pending?.abort()
    setDictating(false)
  }

  const dictateWater = async () => {
    if (!onDictateWater || dictation.current) return
    const controller = new AbortController()
    dictation.current = controller
    setDictating(true)
    setDictationError(false)
    try {
      const transcript = (await onDictateWater(controller.signal))?.trim()
      if (dictation.current !== controller || controller.signal.aborted) return
      if (transcript) openWaterEntry(parseWaterSpeech(transcript, cupMl) ?? undefined, transcript)
    } catch {
      if (dictation.current === controller && !controller.signal.aborted) setDictationError(true)
    } finally {
      if (dictation.current === controller) {
        dictation.current = null
        setDictating(false)
      }
    }
  }

  const commit = () => {
    if (draft === null) return
    if (draft.trim() === '') { onWeight(null); setDraft(null); setError(false); return }
    const kg = parseWeightKg(draft)
    if (kg === null) { setError(true); return }
    onWeight(kg)
    setDraft(null)
    setError(false)
  }
  return (
    <section className="body-card" aria-label={t('body.label')}>
      <div className="water-block">
        <div className="body-head"><Droplets size={18} /><span>{t('body.water')}</span><strong data-testid="water-total">{water} <small>/ {waterGoal} {t('unit.ml')}</small></strong></div>
        <div className="water-progress" aria-hidden="true"><span style={{ width: `${percent}%` }} /></div>
        <div className="water-actions">
          <button type="button" className="button button-outline button-small water-add" data-testid="water-half-cup" disabled={dictating} onClick={() => quickAdd(halfCup)}>{t('body.halfCup', { ml: halfCup })}</button>
          <button type="button" className="button button-outline button-small water-add" data-testid="water-full-cup" disabled={dictating} onClick={() => quickAdd(cupMl)}>{t('body.fullCup', { ml: cupMl })}</button>
        </div>
        <div className="water-actions" style={toolsLayout}>
          <button type="button" className="button button-outline button-small" data-testid="water-custom" disabled={dictating} onClick={() => openWaterEntry()}><Plus size={16} /> {t('body.otherWater')}</button>
          <button type="button" className="button button-outline button-small" data-testid="water-cup-settings" disabled={dictating} onClick={() => setCupDraft(String(cupMl))}>{t('body.cupSettings')}</button>
          {onDictateWater && <button type="button" className="button button-outline button-small" data-testid="water-dictate" disabled={dictating} onClick={() => void dictateWater()}><Mic size={16} /> {t('body.dictateWater')}</button>}
          {dictating && <button type="button" className="button button-ghost button-small" onClick={cancelDictation}>{t('common.cancel')}</button>}
        </div>
        {dictating && <p className="form-hint" role="status">{t('body.dictatingWater')}</p>}
        {dictationError && <p className="form-error" role="alert">{t('body.waterDictationError')}</p>}
        <ul aria-label={t('body.waterEntries')} data-testid="water-entries" style={{ margin: '8px 0 0', padding: 0, listStyle: 'none' }}>
          {activeEntries.map((entry) => {
            const time = recordedClock(entry.consumedAt, entry.utcOffsetMinutes)
            return <li key={entry.id} className="water-actions" data-testid="water-entry">
              <small style={{ flex: 1 }}><time dateTime={entry.consumedAt}>{time}</time> · {t('body.waterAmount', { ml: entry.ml })}</small>
              <button type="button" className="icon-button" data-testid="water-entry-edit" aria-label={t('body.editWaterAt', { time, ml: entry.ml })} disabled={dictating}
                onClick={() => setWaterDraft({ ml: String(entry.ml), time, entry })}><PencilLine size={16} /></button>
              <button type="button" className="delete-button" data-testid="water-entry-delete" aria-label={t('body.deleteWaterAt', { time, ml: entry.ml })} disabled={dictating}
                onClick={() => onDeleteWater(entry)}><Trash2 size={16} /></button>
            </li>
          })}
        </ul>
      </div>
      <div className="weight-block">
        <label className="body-head" htmlFor="body-weight"><Scale size={18} /><span>{t('body.weight')}</span></label>
        <div className="weight-entry">
          <input id="body-weight" className="text-input" inputMode="decimal" maxLength={5} placeholder={t('body.weightPlaceholder')}
            value={draft ?? (weight !== undefined ? amount(weight) : '')} aria-invalid={error || undefined}
            onChange={(event) => { setDraft(event.target.value.replace(/[^\d.,]/g, '')); setError(false) }}
            onBlur={commit} onKeyDown={(event) => { if (event.key === 'Enter') { event.preventDefault(); commit() } }} />
          <span>{t('unit.kg')}</span>
        </div>
        {error && <p className="form-error" role="alert">{t('body.weightError')}</p>}
      </div>
      {waterDraft && <Modal title={t(waterDraft.entry ? 'body.editWater' : 'body.addWater')} onClose={() => setWaterDraft(null)}>
        <form style={formLayout} onSubmit={(event) => { event.preventDefault(); void saveWaterEntry() }}>
          {waterDraft.transcript && <p className="form-hint" data-testid="water-dictation-preview">{t('body.waterHeard', { text: waterDraft.transcript })}</p>}
          {waterDraft.transcript && ml === null && <p className="form-hint">{t('body.waterUnknownMeasure')}</p>}
          <label className="field-group">
            <span>{t('body.waterVolume')}</span>
            <input className="text-input" inputMode="numeric" value={waterDraft.ml} maxLength={5} data-testid="water-volume" data-autofocus
              onChange={(event) => setWaterDraft({ ...waterDraft, ml: event.target.value })} />
          </label>
          <label className="field-group">
            <span>{t(requireTime ? 'body.waterTime' : 'body.waterTimeOptional')}</span>
            <input className="text-input" type="time" value={time} required={requireTime} data-testid="water-time"
              onChange={(event) => setWaterDraft({ ...waterDraft, time: event.target.value })} />
          </label>
          <button type="submit" className="button button-primary" data-testid="water-entry-confirm" disabled={ml === null || !validTime || savingWater}>{t(waterDraft.entry ? 'body.saveWater' : 'body.recordWater')}</button>
        </form>
      </Modal>}
      {cupDraft !== null && <Modal title={t('body.cupSettings')} onClose={() => setCupDraft(null)}>
        <form style={formLayout} onSubmit={(event) => {
          event.preventDefault()
          if (nextCup === null) return
          onCupMl(nextCup)
          setCupDraft(null)
        }}>
          <label className="field-group">
            <span>{t('body.cupVolume')}</span>
            <input className="text-input" inputMode="numeric" value={cupDraft} maxLength={4} data-testid="water-cup-volume" data-autofocus
              onChange={(event) => setCupDraft(event.target.value)} />
          </label>
          <p className="form-hint">{t('body.cupRange')}</p>
          <button type="submit" className="button button-primary" data-testid="water-cup-confirm" disabled={nextCup === null}>{t('body.saveCup')}</button>
        </form>
      </Modal>}
    </section>
  )
}
