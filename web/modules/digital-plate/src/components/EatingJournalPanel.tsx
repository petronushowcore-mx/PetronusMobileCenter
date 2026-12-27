import { useEffect, useRef, useState } from 'react'
import { isDishCode } from '@/data/foods'
import { dishName } from '@/data/localize'
import { useI18n } from '@/i18n/context'
import type { EatingJournal, HungerSummary } from '@/lib/eatingJournal'
import { recordedClock } from '@/lib/intakeTime'
import './EatingJournalPanel.css'

const OTHER_SIGNALS = ['thirst', 'craving', 'unsure'] as const
const GOALS = ['none', 'wellbeing', 'weight'] as const
const MEASUREMENTS = [
  ['weightKg', 1500],
  ['waistCm', 1000],
  ['bodyFatPercent', 100],
  ['heightCm', 300],
] as const
const EMPTY_MEASUREMENT = { weightKg: '', waistCm: '', bodyFatPercent: '', heightCm: '' }
const EMPTY_WINDOW = { start: '', end: '' }
const CLOCK = /^(?:[01]\d|2[0-3]):[0-5]\d$/u

type Settings = EatingJournal['settings']
type SignalKind = EatingJournal['signals'][number]['kind']
type MeasurementInput = Pick<EatingJournal['measurements'][number], (typeof MEASUREMENTS)[number][0]>
type WriteArea = 'signal' | 'settings' | 'fast' | 'measurement'

export type EatingJournalPanelProps = {
  journal: EatingJournal
  hungerSummary: readonly HungerSummary[]
  today: boolean
  date: string
  readOnly?: boolean
  elapsedSinceMeal: (entry: EatingJournal['signals'][number]) => number | null
  onSignal: (kind: SignalKind) => Promise<boolean>
  onSettings: (settings: Settings) => Promise<boolean>
  onStartFast: () => Promise<boolean>
  onStopFast: () => Promise<boolean>
  onMeasurement: (input: MeasurementInput) => Promise<boolean>
}

function recordedDay(at: string, offsetMinutes: number): string {
  return new Date(Date.parse(at) + offsetMinutes * 60_000).toISOString().slice(0, 10)
}

function parseMeasurement(draft: typeof EMPTY_MEASUREMENT): MeasurementInput | null {
  const input: MeasurementInput = {}
  for (const [key, max] of MEASUREMENTS) {
    const text = draft[key].trim()
    if (!text) continue
    if (!/^\d{1,4}(?:[.,]\d{1,2})?$/u.test(text)) return null
    const value = Number(text.replace(',', '.'))
    // A body-fat percentage can be zero. Weight, waist and height are positive measurements.
    if (value > max || (value === 0 && key !== 'bodyFatPercent')) return null
    input[key] = value
  }
  return Object.keys(input).length ? input : null
}

export default function EatingJournalPanel({
  journal, hungerSummary, today, date, readOnly = false, elapsedSinceMeal, onSignal, onSettings, onStartFast, onStopFast, onMeasurement,
}: EatingJournalPanelProps) {
  const { t, amount, locale, day } = useI18n()
  const [goalDraft, setGoalDraft] = useState<Pick<Settings, 'goal' | 'reminders'> | null>(null)
  const [windowDraft, setWindowDraft] = useState<NonNullable<Settings['window']> | null>(null)
  const [measurementDraft, setMeasurementDraft] = useState(EMPTY_MEASUREMENT)
  const [notice, setNotice] = useState<{ date: string; goal?: Settings['goal'] } | null>(null)
  const [pending, setPending] = useState<ReadonlySet<WriteArea>>(() => new Set())
  const [failure, setFailure] = useState(false)
  const writes = useRef(new Set<WriteArea>())
  const alive = useRef(true)
  const settings = journal.settings
  const selectedGoal = goalDraft ?? settings
  const selectedWindow = windowDraft ?? settings.window ?? EMPTY_WINDOW
  const validWindow = CLOCK.test(selectedWindow.start) && CLOCK.test(selectedWindow.end) && selectedWindow.start !== selectedWindow.end
  const savedGoalChanged = selectedGoal.goal !== settings.goal || selectedGoal.reminders !== settings.reminders
  const measurement = parseMeasurement(measurementDraft)
  const activeFast = journal.fasts.find((fast) => !fast.endedAt)
  const signalEntries = journal.signals.filter((entry) => recordedDay(entry.at, entry.utcOffsetMinutes) === date)
    .sort((a, b) => b.at.localeCompare(a.at))
  const measurementEntries = journal.measurements.filter((entry) => recordedDay(entry.at, entry.utcOffsetMinutes) === date)
    .sort((a, b) => b.at.localeCompare(a.at))
  const fastEntries = journal.fasts.filter((fast) => {
    if (!fast.endedAt) return false
    const days = [recordedDay(fast.startedAt, fast.startUtcOffsetMinutes),
      recordedDay(fast.endedAt, fast.endUtcOffsetMinutes ?? fast.startUtcOffsetMinutes)].sort()
    return days[0] <= date && date <= days[1]
  })
    .sort((a, b) => b.startedAt.localeCompare(a.startedAt))
  const shownNotice = today && notice?.date === date ? notice : null
  const reflectedGoal = shownNotice?.goal && settings.reminders && settings.goal === shownNotice.goal ? shownNotice.goal : null
  const settingsDisabled = readOnly || pending.has('settings')

  useEffect(() => {
    alive.current = true
    return () => { alive.current = false }
  }, [])

  const point = (at: string, offset: number) => {
    const time = recordedClock(at, offset)
    const localDay = recordedDay(at, offset)
    return localDay === date ? time : day(localDay) + ' ' + time
  }

  const elapsed = (minutes: number | null): string | null => {
    if (minutes === null || !Number.isFinite(minutes) || minutes < 0) return null
    const whole = Math.floor(minutes)
    if (whole === 0) return t('journal.durationUnderMinute')
    const hours = Math.floor(whole / 60)
    if (hours === 0) return t('journal.durationMinutes', { minutes: whole })
    const remainder = whole % 60
    return remainder ? t('journal.durationHoursMinutes', { hours, minutes: remainder }) : t('journal.durationHours', { hours })
  }

  const write = async (area: WriteArea, operation: () => Promise<boolean>, afterSave?: () => void) => {
    if (readOnly || writes.current.has(area)) return
    writes.current.add(area)
    setPending(new Set(writes.current))
    setFailure(false)
    try {
      const saved = await operation()
      if (!alive.current) return
      if (saved) afterSave?.()
      else setFailure(true)
    } catch {
      if (alive.current) setFailure(true)
    } finally {
      writes.current.delete(area)
      if (alive.current) setPending(new Set(writes.current))
    }
  }

  const mark = (kind: SignalKind) => {
    const goal = kind === 'craving' && settings.reminders && settings.goal !== 'none' ? settings.goal : undefined
    setNotice(null)
    void write('signal', () => onSignal(kind), () => setNotice({ date, goal }))
  }

  return (
    <section className="eating-journal" aria-label={t('journal.title')} data-testid="eating-journal">
      <div className="eating-journal__header">
        <h2>{t('journal.title')}</h2>
        {today && <button type="button" className="button button-primary" data-testid="journal-mark-hunger" disabled={readOnly || pending.has('signal')} onClick={() => mark('hunger')}>{t('journal.signal.hunger')}</button>}
      </div>
      {readOnly && <p className="form-hint">{t('journal.readOnly')}</p>}
      {today && <details data-testid="journal-other-signals">
        <summary>{t('journal.otherSignals')}</summary>
        <div className="eating-journal__actions">
          {OTHER_SIGNALS.map((kind) => <button key={kind} type="button" className="button button-outline button-small" data-testid={`journal-mark-${kind}`}
            disabled={readOnly || pending.has('signal')} onClick={() => mark(kind)}>{t(`journal.signal.${kind}`)}</button>)}
        </div>
      </details>}
      {shownNotice && <div className="eating-journal__prompt" role="status" data-testid="journal-current-prompt">
        <p>{t('journal.prompt')}</p>
        {reflectedGoal && <p data-testid="journal-goal-reflection">{t('journal.goalReflection', { goal: t(`journal.goal.${reflectedGoal}`).toLocaleLowerCase(locale) })}</p>}
      </div>}
      {signalEntries.length > 0 && <details data-testid="journal-signals">
        <summary>{t('journal.signals')}</summary>
        <ul className="eating-journal__list">
          {signalEntries.map((entry) => {
            const duration = entry.kind === 'hunger' ? elapsed(elapsedSinceMeal(entry)) : null
            return <li key={entry.id}>
              <time dateTime={entry.at}>{recordedClock(entry.at, entry.utcOffsetMinutes)}</time> · {t(`journal.signal.${entry.kind}`)}
              {duration && <span data-testid="journal-hunger-elapsed"> · {t('journal.elapsedAfterMeal', { duration })}</span>}
            </li>
          })}
        </ul>
      </details>}
      {hungerSummary.length > 0 && <details data-testid="journal-summary">
        <summary>{t('journal.afterMeal')}</summary>
        <ul className="eating-journal__list">
          {hungerSummary.map((row) => {
            const title = isDishCode(row.dishName) ? dishName(row.dishName, locale) : row.dishName
            return <li key={row.latestMealId}>
              <strong>{t(`meal.${row.mealType}`)} · {title}</strong>
              <p>{t('journal.hungerSummary', { minutes: amount(row.medianMinutes), count: row.count })}</p>
            </li>
          })}
        </ul>
      </details>}
      {today && <details data-testid="journal-goal-settings">
        <summary>{t('journal.goalSettings')}</summary>
        <form onSubmit={(event) => {
          event.preventDefault()
          if (!savedGoalChanged) return
          void write('settings', () => onSettings({ ...settings, goal: selectedGoal.goal, reminders: selectedGoal.goal !== 'none' && selectedGoal.reminders }), () => setGoalDraft(null))
        }}>
          <fieldset disabled={settingsDisabled}>
            <label className="field-group">
              <span>{t('journal.goalLabel')}</span>
              <select className="text-input" value={selectedGoal.goal} data-testid="journal-goal" onChange={(event) => {
                const goal = GOALS.find((candidate) => candidate === event.target.value)
                if (goal) setGoalDraft({ goal, reminders: goal !== 'none' && selectedGoal.reminders })
              }}>
                {GOALS.map((goal) => <option key={goal} value={goal}>{t(`journal.goal.${goal}`)}</option>)}
              </select>
            </label>
            <label className="check-row"><input type="checkbox" data-testid="journal-reminders" checked={selectedGoal.goal !== 'none' && selectedGoal.reminders}
              disabled={selectedGoal.goal === 'none'} onChange={(event) => setGoalDraft({ goal: selectedGoal.goal, reminders: event.target.checked })} /> <span>{t('journal.reminders')}</span></label>
            <button type="submit" className="button button-outline button-small" data-testid="journal-goal-save" disabled={!savedGoalChanged}>{t('journal.save')}</button>
          </fieldset>
        </form>
      </details>}
      <details data-testid="journal-fasting">
        <summary>{t('journal.fasting')}</summary>
        <div className="eating-journal__fast-control">
          {activeFast && <span>{t('journal.fastStarted', { time: point(activeFast.startedAt, activeFast.startUtcOffsetMinutes) })}</span>}
          {(today || activeFast) && <button type="button" className="button button-outline button-small" data-testid={activeFast ? 'journal-fast-stop' : 'journal-fast-start'}
            disabled={readOnly || pending.has('fast')} onClick={() => void write('fast', activeFast ? onStopFast : onStartFast)}>{t(activeFast ? 'journal.stopFast' : 'journal.startFast')}</button>}
        </div>
        <div className="eating-journal__window" data-testid="journal-window">
          <strong>{t('journal.window')}</strong>
          <p className="form-hint">{settings.window ? t(settings.window.end < settings.window.start ? 'journal.windowNextDay' : 'journal.windowSameDay', settings.window) : t('journal.windowUnset')}</p>
          {today && <form onSubmit={(event) => {
            event.preventDefault()
            if (validWindow) void write('settings', () => onSettings({ ...settings, window: selectedWindow }), () => setWindowDraft(null))
          }}>
            <fieldset disabled={settingsDisabled}>
              <div className="eating-journal__fields">
                <label className="field-group"><span>{t('journal.windowStart')}</span><input className="text-input" type="time" value={selectedWindow.start} data-testid="journal-window-start"
                  onChange={(event) => setWindowDraft({ ...selectedWindow, start: event.target.value })} /></label>
                <label className="field-group"><span>{t('journal.windowEnd')}</span><input className="text-input" type="time" value={selectedWindow.end} data-testid="journal-window-end"
                  onChange={(event) => setWindowDraft({ ...selectedWindow, end: event.target.value })} /></label>
              </div>
              {selectedWindow.start && selectedWindow.end && !validWindow && <p className="form-hint">{t('journal.recordConflict')}</p>}
              <div className="eating-journal__actions">
                <button type="submit" className="button button-outline button-small" data-testid="journal-window-save" disabled={!validWindow}>{t('journal.save')}</button>
                {settings.window && <button type="button" className="button button-ghost button-small" data-testid="journal-window-clear"
                  onClick={() => void write('settings', () => onSettings({ goal: settings.goal, reminders: settings.reminders }), () => setWindowDraft(null))}>{t('journal.clearWindow')}</button>}
              </div>
            </fieldset>
          </form>}
        </div>
        {fastEntries.length > 0 && <ul className="eating-journal__list" aria-label={t('journal.fasts')} data-testid="journal-fasts">
          {fastEntries.map((fast) => {
            if (!fast.endedAt) return null
            const duration = elapsed((Date.parse(fast.endedAt) - Date.parse(fast.startedAt)) / 60_000)
            return <li key={fast.id}>
              {t('journal.fastStarted', { time: point(fast.startedAt, fast.startUtcOffsetMinutes) })}
              {' · '}{t('journal.fastEnded', { time: point(fast.endedAt, fast.endUtcOffsetMinutes ?? fast.startUtcOffsetMinutes) })}
              {duration && <span data-testid="journal-fast-duration"> · {t('journal.fastDuration', { duration })}</span>}
            </li>
          })}
        </ul>}
      </details>
      <details data-testid="journal-measurements">
        <summary>{t('journal.measurements')}</summary>
        {today && <form onSubmit={(event) => {
          event.preventDefault()
          if (measurement) void write('measurement', () => onMeasurement(measurement), () => setMeasurementDraft(EMPTY_MEASUREMENT))
        }}>
          <fieldset disabled={readOnly || pending.has('measurement')}>
            <p className="form-hint">{t('journal.measurementOptional')}</p>
            <div className="eating-journal__fields">
              {MEASUREMENTS.map(([name]) => <label className="field-group" key={name}>
                <span>{t(`journal.measurement.${name}`)}</span>
                <input className="text-input" inputMode="decimal" maxLength={7} value={measurementDraft[name]} data-testid={`journal-measurement-${name}`}
                  onChange={(event) => setMeasurementDraft({ ...measurementDraft, [name]: event.target.value })} />
              </label>)}
            </div>
            {!measurement && Object.values(measurementDraft).some((value) => value.trim()) && <p className="form-hint">{t('journal.recordConflict')}</p>}
            <button type="submit" className="button button-outline button-small" data-testid="journal-measurement-save" disabled={!measurement}>{t('journal.save')}</button>
          </fieldset>
        </form>}
        {measurementEntries.length > 0 && <ul className="eating-journal__list" aria-label={t('journal.measurementsList')} data-testid="journal-measurement-history">
          {measurementEntries.map((entry) => <li key={entry.id}>
            <time dateTime={entry.at}>{recordedClock(entry.at, entry.utcOffsetMinutes)}</time>
            <dl className="eating-journal__measures">
              {MEASUREMENTS.map(([name]) => {
                const value = entry[name]
                return value === undefined ? null : <div key={name}><dt>{t(`journal.measurement.${name}`)}</dt><dd>{amount(value)}</dd></div>
              })}
            </dl>
          </li>)}
        </ul>}
      </details>
      {failure && <p className="form-error" role="alert">{t('journal.saveFailed')}</p>}
    </section>
  )
}
