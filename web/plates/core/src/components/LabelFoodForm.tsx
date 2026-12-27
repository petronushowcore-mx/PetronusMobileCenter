import { useEffect, useMemo, useRef, useState } from 'react'
import { AlertCircle, Check, FileText, LoaderCircle, Mic, Plus, ScanText, Square } from 'lucide-react'
import { calculateLabelPortion, parseLabel, type LabelBasis } from '@/lib/label'
import { recognizeLabel } from '@/lib/labelOcr'
import { emptyNutrition, formatAmount } from '@/lib/nutrition'
import { customFoodError, isFiniteInRange, LIMITS } from '@/lib/validation'
import type { MealItem, Nutrition } from '@/types/nutrition'

const LABEL_NUTRIENTS = ['calories', 'protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt'] as const
const REQUIRED_FIELDS = ['calories', 'protein', 'fat', 'carbs'] as const
const FIELD_NAMES: Record<keyof Nutrition, string> = {
  calories: 'kcal', protein: 'Protein, g', fat: 'Fat, g', carbs: 'Carbohydrates, g',
  fiber: 'Fibre, g', sugar: 'Sugar, g', saturatedFat: 'Saturated fat, g', salt: 'Salt, g',
}
const MISSING_NAMES = { calories: 'kcal', protein: 'protein', fat: 'fat', carbs: 'carbohydrates' }

type LabelFields = Record<keyof Nutrition | 'name', string>
type DictationTarget = 'label' | 'portion'
type SpeechResultEvent = { resultIndex?: number; results: ArrayLike<ArrayLike<{ transcript: string }>> }
type SpeechRecognitionLike = {
  lang: string
  continuous: boolean
  interimResults: boolean
  onresult: ((event: SpeechResultEvent) => void) | null
  onerror: (() => void) | null
  onend: (() => void) | null
  start: () => void
  stop: () => void
  abort?: () => void
}

// Retire the capture before calling browser code. Even stop() may fire callbacks.
const discardVoice = (recognition: SpeechRecognitionLike | null) => {
  if (!recognition) return
  recognition.onresult = recognition.onerror = recognition.onend = null
  try {
    if (recognition.abort) recognition.abort()
    else recognition.stop()
  } catch {
    // Already stopped. Detached callbacks cannot update the form.
  }
}
type SpeechRecognitionConstructor = new () => SpeechRecognitionLike

const speechConstructor = () => (window as unknown as {
  SpeechRecognition?: SpeechRecognitionConstructor
  webkitSpeechRecognition?: SpeechRecognitionConstructor
}).SpeechRecognition ?? (window as unknown as { webkitSpeechRecognition?: SpeechRecognitionConstructor }).webkitSpeechRecognition

const emptyFields = (): LabelFields => ({
  name: '', calories: '', protein: '', fat: '', carbs: '', fiber: '', sugar: '', saturatedFat: '', salt: '',
})

const readNutrition = (fields: LabelFields, basis: LabelBasis) => {
  const nutrition = emptyNutrition()
  for (const key of REQUIRED_FIELDS) {
    if (!fields[key].trim()) throw new Error(`Complete the required field ${FIELD_NAMES[key]}.`)
  }
  for (const key of LABEL_NUTRIENTS) {
    const raw = fields[key].trim().replace(',', '.')
    if (raw && !/^(?:\d+(?:\.\d+)?|\.\d+)$/.test(raw)) {
      throw new Error(`Enter a single number without units for “${FIELD_NAMES[key]}”.`)
    }
    const value = raw ? Number(raw) : 0
    const max = key === 'calories' ? LIMITS.maxCaloriesPer100 : LIMITS.maxNutrientPer100
    if (!isFiniteInRange(value, 0, max)) throw new Error(`“${FIELD_NAMES[key]}” must be a number from 0 to ${max}.`)
    nutrition[key] = value
  }
  if (basis === '100g') {
    const issue = customFoodError(nutrition)
    if (issue) throw new Error(issue)
  }
  return nutrition
}

export default function LabelFoodForm({ onAdd, onClose }: { onAdd: (item: MealItem) => void; onClose: () => void }) {
  const [labelText, setLabelText] = useState('')
  const [fields, setFields] = useState<LabelFields>(emptyFields)
  const [basis, setBasis] = useState<LabelBasis | ''>('100g')
  const [basisDetected, setBasisDetected] = useState<boolean | null>(null)
  const [portion, setPortion] = useState('1 tablespoon')
  const [density, setDensity] = useState('1')
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [ocrLoading, setOcrLoading] = useState(false)
  const [ocrProgress, setOcrProgress] = useState(0)
  const [photoName, setPhotoName] = useState('')
  const [dictating, setDictating] = useState<DictationTarget | null>(null)
  const [voiceMessage, setVoiceMessage] = useState('')
  const [stopping, setStopping] = useState(false)
  const recognitionRef = useRef<SpeechRecognitionLike | null>(null)
  const photoRef = useRef<AbortController | null>(null)
  const voiceSupported = Boolean(speechConstructor())

  useEffect(() => () => {
    const active = recognitionRef.current
    recognitionRef.current = null
    discardVoice(active)
    photoRef.current?.abort()
  }, [])

  const cancelVoice = (target?: DictationTarget) => {
    if (!recognitionRef.current || (target && target !== dictating)) return
    const active = recognitionRef.current
    recognitionRef.current = null
    discardVoice(active)
    setDictating(null)
    setStopping(false)
    setVoiceMessage('')
  }

  const cancelPhoto = () => {
    if (!photoRef.current) return
    photoRef.current.abort()
    photoRef.current = null
    setOcrLoading(false)
    setPhotoName('')
    setNotice('Recognition stopped. Your entries are still in the form.')
  }

  const updateField = (key: keyof LabelFields, value: string) => {
    if (key !== 'name') cancelPhoto()
    setFields((current) => ({ ...current, [key]: value }))
    setError('')
  }

  const fillFromText = (text: string, fromPhoto = false) => {
    const parsed = parseLabel(text)
    setFields((current) => {
      const next = { ...current }
      for (const key of LABEL_NUTRIENTS) {
        const value = parsed.found[key]
        next[key] = value === undefined ? '' : String(value).replace('.', ',')
      }
      return next
    })
    setBasis(parsed.basis ?? '')
    setBasisDetected(parsed.ambiguous ? null : parsed.basis !== null)
    if (parsed.ambiguous) {
      setNotice('The label contains several sets of values. Keep one column per 100 g or 100 ml, then choose Parse text. You can also enter the values manually.')
      setError('')
      return
    }
    const messages = [fromPhoto
      ? 'Check the values against the packaging before adding the food.'
      : 'Fields filled from the text. Review them before calculating.']
    if (parsed.convertedFromKj) messages.push('Converted kJ to kcal using a factor of 4.184.')
    if (parsed.uncertainEnergy) messages.push('The calorie value is unclear. Check the packaging and enter one value in kcal.')
    const missing = parsed.missing.filter((key) => key !== 'calories' || !parsed.uncertainEnergy)
    if (missing.length) messages.push(`Missing ${missing.map((key) => MISSING_NAMES[key]).join(', ')}.`)
    setNotice(messages.join(' '))
    setError('')
  }

  const parseText = () => {
    cancelVoice('label')
    cancelPhoto()
    if (!labelText.trim()) {
      setError('Paste or dictate the label text.')
      return
    }
    fillFromText(labelText)
  }

  const startDictation = (target: DictationTarget) => {
    const Constructor = speechConstructor()
    if (!Constructor) {
      setVoiceMessage('This browser does not support speech recognition. Enter text manually to use all calculations.')
      return
    }
    if (dictating === target) {
      // A regular stop may deliver the final transcript before the end event.
      if (stopping) return cancelVoice()
      try {
        setStopping(true)
        setVoiceMessage('Finishing dictation…')
        recognitionRef.current?.stop()
      } catch {
        cancelVoice()
        setVoiceMessage('Could not finish dictation. Review the text or enter it manually.')
      }
      return
    }
    cancelVoice()
    try {
      const recognition = new Constructor()
      recognitionRef.current = recognition
      recognition.lang = 'en-GB'
      recognition.continuous = false
      recognition.interimResults = false
      let received = false
      const finish = (failed: boolean) => {
        if (recognitionRef.current !== recognition) return
        recognitionRef.current = null
        setDictating(null)
        setStopping(false)
        if (failed) setVoiceMessage('Dictation failed. Review the text or enter it manually.')
        else setVoiceMessage(received ? 'Dictated text added. Check it before calculating.' : 'No speech recognised. Try again.')
      }
      recognition.onresult = (event) => {
        if (recognitionRef.current !== recognition) return
        const transcript = Array.from(event.results).slice(event.resultIndex ?? 0)
          .map((result) => result[0]?.transcript).join(' ').trim()
        if (!transcript) return
        received = true
        if (target === 'label') setLabelText((current) => `${current} ${transcript}`.trim())
        else setPortion(transcript)
      }
      recognition.onerror = () => finish(true)
      recognition.onend = () => finish(false)
      setDictating(target)
      setVoiceMessage('Listening. Your browser may use an online speech recognition service.')
      recognition.start()
    } catch {
      cancelVoice()
      setVoiceMessage('Could not start dictation. Enter text manually.')
    }
  }

  const handlePhoto = async (file?: File) => {
    if (!file || ocrLoading) return
    if (!file.type.startsWith('image/')) {
      setError('Choose a JPG, PNG or WebP image of the label.')
      return
    }
    cancelVoice('label')
    const controller = new AbortController()
    const { signal } = controller
    photoRef.current = controller
    setOcrLoading(true)
    setOcrProgress(0)
    setPhotoName(file.name)
    setError('')
    setNotice('OCR loads from the app. Your photo stays on this device.')
    try {
      const text = await recognizeLabel(file, (progress) => {
        if (!signal.aborted) setOcrProgress(progress)
      }, signal, () => {
        if (signal.aborted) return
        setOcrProgress(0)
        setNotice('Reading the label again…')
      })
      if (signal.aborted) return
      if (!text.trim()) throw new Error('No text found in the photo')
      setLabelText(text)
      fillFromText(text, true)
    } catch (ocrError) {
      if (signal.aborted) return
      setNotice('')
      const detail = ocrError instanceof Error ? ocrError.message : typeof ocrError === 'string' ? ocrError : 'unknown OCR error'
      setError(`Could not read the label. ${detail}. Paste the text or enter the values manually.`)
    } finally {
      if (photoRef.current === controller) {
        photoRef.current = null
        setOcrLoading(false)
      }
    }
  }

  const calculation = useMemo(() => {
    if (!basis) return null
    try {
      return calculateLabelPortion(basis, readNutrition(fields, basis), portion, Number(density.replace(',', '.')))
    } catch {
      return null
    }
  }, [basis, density, fields, portion])

  const addLabelItem = () => {
    if (!basis) {
      setError('Choose the basis shown on the label, 100 g or 100 ml.')
      return
    }
    const name = fields.name.trim()
    if (!name || name.length > LIMITS.maxFoodNameLength) {
      setError(`Enter a food name of up to ${LIMITS.maxFoodNameLength} characters.`)
      return
    }
    try {
      const result = calculateLabelPortion(basis, readNutrition(fields, basis), portion, Number(density.replace(',', '.')))
      if (!isFiniteInRange(result.grams, LIMITS.minGrams, LIMITS.maxGrams)) {
        throw new Error(`The final weight must be from ${LIMITS.minGrams} to ${LIMITS.maxGrams} g.`)
      }
      for (const key of LABEL_NUTRIENTS) {
        const max = key === 'calories' ? 2000 : LIMITS.maxNutrientPer100
        if (!isFiniteInRange(result.snapshotNutrition[key], 0, max)) {
          throw new Error('The density and basis produce values outside the allowed range. Check your entries.')
        }
      }
      onAdd({
        id: `label-${Date.now()}`,
        name,
        grams: result.grams,
        nutrition: result.snapshotNutrition,
        missingNutrients: LABEL_NUTRIENTS.filter(
          (key): key is Exclude<keyof Nutrition, 'calories'> => key !== 'calories' && !fields[key].trim(),
        ),
        source: 'custom',
      })
      onClose()
    } catch (calculationError) {
      setError(calculationError instanceof Error ? calculationError.message : 'Check the label and portion details.')
    }
  }

  return (
    <div className="label-form">
      <section className="label-source-section">
        <div className="label-section-heading"><FileText size={20} /><div><h3>1. Add label text</h3><p>Paste or dictate the text or take a photo of the packaging.</p></div></div>
        <label className="field-group"><span>Text on the packaging</span><textarea className="text-input label-textarea" value={labelText} onChange={(event) => {
          cancelPhoto()
          cancelVoice('label')
          setLabelText(event.target.value)
        }} placeholder={'For example, per 100 g, 240 kcal, protein 3.5 g, fat 12.2 g, carbohydrates 30.1 g'} /></label>
        <p className="form-hint">Parsing new text or a new photo replaces the values and basis, including manual edits. The name stays the same.</p>
        <div className="label-source-actions">
          <button className="button button-outline" onClick={parseText}><Check size={17} /> Parse text</button>
          <button className="button button-outline" onClick={() => startDictation('label')} disabled={!voiceSupported || ocrLoading}>{dictating === 'label' ? <Square size={16} /> : <Mic size={17} />}{dictating === 'label' ? (stopping ? 'Cancel dictation' : 'Stop') : 'Dictate'}</button>
          <label className={`button button-outline label-photo-button ${ocrLoading ? 'disabled' : ''}`}><ScanText size={17} />{ocrLoading ? 'Reading…' : 'Label photo'}<input className="visually-hidden" type="file" accept="image/jpeg,image/png,image/webp" disabled={ocrLoading} onChange={(event) => {
            const file = event.target.files?.[0]
            event.target.value = ''
            void handlePhoto(file)
          }} /></label>
          {ocrLoading && <button className="button button-outline" onClick={cancelPhoto}><Square size={16} /> Stop label recognition</button>}
        </div>
        {photoName && <p className="form-hint">Photo {photoName}. Used only for OCR. The photo is discarded afterwards.</p>}
        {ocrLoading && <div className="ocr-progress" role="status"><LoaderCircle className="spin" size={17} /><span>Local OCR {ocrProgress > 0 ? `${ocrProgress}%` : 'preparing the worker, WASM and language data'}</span></div>}
        <p className="form-hint">Tesseract.js reads the label on your device. The app includes the worker, WASM and English language data. OCR requires no external download. Accuracy depends on the photo. Always check the values.</p>
        {!voiceSupported && <p className="form-hint">Use text input if speech recognition is unavailable. OCR and calculations still work.</p>}
        {voiceMessage && <p className="form-hint" role="status">{voiceMessage}</p>}
      </section>

      <section className="label-fields-section">
        <div className="label-section-heading"><Check size={20} /><div><h3>2. Check the values</h3><p>You can edit any field. Calories, protein, fat and carbohydrates are required. Leave missing values blank.</p></div></div>
        <label className="field-group field-span"><span>Food name *</span><input className="text-input" value={fields.name} maxLength={LIMITS.maxFoodNameLength} onChange={(event) => updateField('name', event.target.value)} placeholder="For example, tartar sauce" /></label>
        <label className="field-group field-span"><span>Label basis</span><select className="text-input" value={basis} onChange={(event) => { cancelPhoto(); setBasis(event.target.value as LabelBasis); setBasisDetected(null); setError('') }}><option value="" disabled>Choose basis</option><option value="100g">Per 100 g</option><option value="100ml">Per 100 ml</option></select></label>
        {basisDetected === false && <p className="label-warning field-span"><AlertCircle size={15} /> No basis found in the text. Confirm 100 g or 100 ml manually.</p>}
        <div className="label-nutrient-grid field-span">
          {LABEL_NUTRIENTS.map((key) => <label className="field-group" key={key}><span>{FIELD_NAMES[key]}{REQUIRED_FIELDS.includes(key as typeof REQUIRED_FIELDS[number]) ? ' *' : ''}</span><input className="text-input" type="text" inputMode="decimal" value={fields[key]} onChange={(event) => updateField(key, event.target.value)} placeholder="—" /></label>)}
        </div>
        {notice && <p className="label-notice field-span" role="status">{notice}</p>}
      </section>

      <section className="label-portion-section">
        <div className="label-section-heading"><Plus size={20} /><div><h3>3. Enter a portion</h3><p>A spoonful is a volume. Its weight depends on the density of the food.</p></div></div>
        <div className="label-portion-grid">
          <label className="field-group"><span>Portion</span><input className="text-input" value={portion} onChange={(event) => {
            cancelVoice('portion')
            setPortion(event.target.value)
          }} placeholder="1 tablespoon" /></label>
          <button className="button button-outline label-portion-voice" onClick={() => startDictation('portion')} disabled={!voiceSupported}>{dictating === 'portion' ? <Square size={16} /> : <Mic size={17} />}{dictating === 'portion' ? (stopping ? 'Cancel dictation' : 'Stop') : 'Dictate portion'}</button>
          <label className="field-group"><span>Density, g/ml</span><input className="text-input" type="number" min="0.01" max="5" step="0.01" value={density} onChange={(event) => setDensity(event.target.value)} /></label>
        </div>
        <p className="form-hint">A tablespoon holds 15 ml and a teaspoon holds 5 ml. Weight in grams equals volume times density. Adjust the default density of 1.0 g/ml to suit the food.</p>
        {calculation ? <div className="label-calculation" role="status"><strong>{formatAmount(calculation.nutrition.calories)} kcal · {formatAmount(calculation.grams)} g</strong><span>P {formatAmount(calculation.nutrition.protein)} g · F {formatAmount(calculation.nutrition.fat)} g · C {formatAmount(calculation.nutrition.carbs)} g</span><p>{calculation.formula}</p></div> : <p className="form-hint">Complete the required fields and enter a valid portion to see the result and formula.</p>}
      </section>

      {error && <p className="form-error" role="alert">{error}</p>}
      <button className="button button-primary button-full" onClick={addLabelItem} disabled={ocrLoading || dictating !== null || !basis}><Plus size={18} /> Add to dish</button>
    </div>
  )
}
