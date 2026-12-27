import { useRef, useState, type ReactNode } from 'react'
import { ArrowLeft, CalendarDays, Camera, SlidersHorizontal, Sparkles, ChevronLeft, ChevronRight, CircleHelp, Download, LoaderCircle, PencilLine, RefreshCw, Repeat2, Settings2, Trash2, TriangleAlert, Upload, Utensils } from 'lucide-react'
import { dishName, itemName } from '@/data/localize'
import { isRetryable } from '@/queue/processQueue'
import { useI18n } from '@/i18n/context'
import { dayTotals } from '@/lib/daily'
import { recordedClock } from '@/lib/intakeTime'
import { waterForDay, waterIntakesForDay } from '@/storage/bodyStore'
import { energyShares, localDateKey, macroTargets, shiftDateKey, sumNutrition } from '@/lib/nutrition'
import type { BodyLog, Goals, Meal, Settings, WaterIntake } from '@/types/nutrition'
import BodyCard from './BodyCard'

export default function DiaryView({
  meals,
  date,
  goals,
  online,
  syncing,
  onDateChange,
  onOpenGoals,
  onDeleteMeal,
  onEditMeal,
  onRepeatMeal,
  journalPanel,
  onNewAnalysis,
  onRetryQueue,
  onExport,
  onImport,
  settings,
  body,
  onAddWater,
  onEditWater,
  onDeleteWater,
  onCupMl,
  onDictateWater,
  onWeight,
  onOpenSettings,
  readOnly = false,
}: {
  meals: Meal[]
  date: string
  goals: Goals
  online: boolean
  syncing: boolean
  onDateChange: (date: string) => void
  onOpenGoals: () => void
  onDeleteMeal: (meal: Meal) => void
  onEditMeal: (meal: Meal) => void
  onRepeatMeal: (meal: Meal) => void
  journalPanel: ReactNode
  onNewAnalysis: () => void
  onRetryQueue: () => void
  onExport: (includePhotos: boolean) => void
  onImport: (file: File) => void
  settings: Settings
  body: BodyLog
  onAddWater: (ml: number, time?: string) => Promise<boolean>
  onEditWater: (entry: WaterIntake, ml: number, time: string) => Promise<boolean>
  onDeleteWater: (entry: WaterIntake) => void
  onCupMl: (ml: number) => void
  onDictateWater?: (signal: AbortSignal) => Promise<string | null>
  onWeight: (kg: number | null) => void
  onOpenSettings: () => void
  readOnly?: boolean
}) {
  const { t, locale, amount, day } = useI18n()
  const importRef = useRef<HTMLInputElement>(null)
  const [withPhotos, setWithPhotos] = useState(false)
  const today = localDateKey()
  const dayMeals = meals.filter((meal) => meal.date === date).sort((a, b) => (a.consumedAt ?? a.createdAt).localeCompare(b.consumedAt ?? b.createdAt))
  const totals = dayTotals(meals, date, settings)
  const { counted, nutrition, vegetables, checks } = totals
  const targets = macroTargets(goals)
  const shares = energyShares(nutrition)
  const remaining = goals.calories - nutrition.calories
  const caloriePercent = goals.calories > 0 ? Math.min(100, Math.round(nutrition.calories / goals.calories * 100)) : 0
  const isToday = date === today
  const now = new Date().toISOString()
  const lastBreakfast = meals.reduce<Meal | undefined>((selected, meal) => {
    const at = meal.consumedAt ?? meal.createdAt
    if (meal.type !== 'breakfast' || meal.status !== 'done' || !meal.ownerConfirmedAt || !meal.items.length || at > now) return selected
    return !selected || at > (selected.consumedAt ?? selected.createdAt) ? meal : selected
  }, undefined)
  const pending = meals.filter((meal) => meal.status === 'pending').length
  const needsUser = meals.filter((meal) => meal.status === 'review' || meal.status === 'failed').length
  const retryable = meals.filter(isRetryable).length

  const mealTitle = (meal: Meal) => meal.status !== 'done' && !meal.items.length ? t('diary.pendingTitle') : meal.dishCode === 'provider' ? meal.dishLabel ?? t('analysis.providerDish') : dishName(meal.dishCode, locale)

  return (
    <main className="diary-page page-shell">
      <section className="page-intro diary-intro">
        <div><span className="overline">{t('diary.overline')}</span><h1>{t('diary.title')}</h1><p>{t('diary.subtitle')}</p></div>
        <div className="intro-actions">
          <button className="button button-outline" onClick={onOpenGoals}><Settings2 size={18} /> {t('diary.goal')}</button>
          <button className="button button-outline settings-button" onClick={onOpenSettings}><SlidersHorizontal size={18} /> {t('diary.settings')}</button>
        </div>
      </section>

      {(pending > 0 || needsUser > 0) && (
        <section className="queue-banner" aria-live="polite">
          {syncing ? <LoaderCircle className="spin" size={20} /> : <CircleHelp size={20} />}
          <div>
            {pending > 0 && <strong>{t('queue.pending', { count: pending })}</strong>}
            {pending > 0 && <p>{online ? t('queue.onlineHint') : t('queue.offlineHint')}</p>}
            {needsUser > 0 && <p>{t('queue.needsUser', { count: needsUser })}</p>}
            {retryable > pending && <p>{t('queue.retryFailed')}</p>}
          </div>
          {retryable > 0 && !readOnly && <button className="button button-small button-outline" onClick={onRetryQueue} disabled={syncing}><RefreshCw size={16} /> {t('queue.retry')}</button>}
        </section>
      )}

      <div className="date-switcher">
        <button className="icon-button" onClick={() => onDateChange(shiftDateKey(date, -1))} aria-label={t('diary.prevDay')}><ChevronLeft size={21} /></button>
        <div><CalendarDays size={18} /><strong>{day(date)}</strong>{isToday && <span>{t('diary.today')}</span>}</div>
        <button className="icon-button" onClick={() => onDateChange(shiftDateKey(date, 1))} aria-label={t('diary.nextDay')} disabled={date >= today}><ChevronRight size={21} /></button>
        {!isToday && <button className="today-button" onClick={() => onDateChange(today)}>{t('diary.today')}</button>}
      </div>

      <section className="day-summary">
        <div className="calorie-ring" style={{ background: `conic-gradient(var(--lime-deep) ${caloriePercent * 3.6}deg, var(--line-soft) 0deg)` }}>
          <div><strong>{Math.round(nutrition.calories)}</strong><span>{t('diary.ofGoal', { goal: goals.calories })}</span></div>
        </div>
        <div className="calorie-copy"><span className="overline">{t('diary.energy')}</span><h2>{remaining >= 0 ? t('diary.remaining', { kcal: Math.round(remaining) }) : t('diary.over', { kcal: Math.round(Math.abs(remaining)) })}</h2><p>{counted.length ? t('diary.mealsCount', { count: counted.length, percent: caloriePercent }) : t('diary.firstMeal')}</p></div>
        <div className="summary-macros">
          {([['protein', nutrition.protein, targets.protein], ['fat', nutrition.fat, targets.fat], ['carbs', nutrition.carbs, targets.carbs]] as const).map(([key, value, target]) => (
            <div className="summary-macro" key={key}><div><span>{t(`macro.${key}` as const)}</span><strong>{amount(value)} <small>/ {target} {t('unit.g')}</small></strong></div><div className="macro-progress"><span className={key} style={{ width: `${Math.min(100, value / (target || 1) * 100)}%` }} /></div><em>{t('analysis.energyShare', { percent: shares[key] })}</em></div>
          ))}
        </div>
      </section>

      <section className="who-daily-strip" aria-label={t('diary.extraLabel')}>
        <div className={checks.veg ? 'ok' : ''}><span>{t('diary.veg')}</span><strong data-testid="veg-goal">{Math.round(vegetables)} <small>/ {settings.vegGoal} {t('unit.g')}</small></strong><em>{t(settings.vegCountProduce ? 'diary.vegHintProduce' : 'diary.vegHint')}</em></div>
        <div className={checks.fiber ? 'ok' : ''}><span>{t('nutrient.fiberShort')}</span><strong>{amount(nutrition.fiber)} <small>/ {settings.fiberGoal} {t('unit.g')}</small></strong><em>{t('diary.fiberHint')}</em></div>
        <div className={checks.salt ? '' : 'warn'}><span>{t('nutrient.saltShort')}</span><strong>{amount(nutrition.salt)} <small>/ &lt;{amount(settings.saltMax)} {t('unit.g')}</small></strong><em>{t('diary.saltHint')}</em></div>
        <div className={checks.sugar ? '' : 'warn'}><span>{t('nutrient.sugarShort')}</span><strong>{amount(nutrition.sugar)} <small>/ ≤{settings.sugarMax} {t('unit.g')}</small></strong><em>{t('diary.sugarHint')}</em></div>
      </section>

      {journalPanel}

      <BodyCard key={date} water={waterForDay(body, date)} waterGoal={settings.waterGoal} weight={body.weight[date]}
        cupMl={settings.waterCupMl ?? 350} entries={waterIntakesForDay(body, date)} quickSave={isToday}
        onAddWater={onAddWater} onEditWater={onEditWater} onDeleteWater={onDeleteWater}
        onCupMl={onCupMl} onDictateWater={onDictateWater} onWeight={onWeight} />

      <section className="meals-section">
        <div className="section-title-row"><div><h2>{t('diary.meals')}</h2><p>{t('diary.storedHere')}</p></div><button className="button button-primary button-small" onClick={onNewAnalysis}><Camera size={17} /> {t('diary.newAnalysis')}</button></div>
        {isToday && !readOnly && lastBreakfast && (
          <button type="button" className="link-button" data-testid="repeat-breakfast" onClick={() => onRepeatMeal(lastBreakfast)}>
            <Repeat2 size={16} /> {t('journal.repeatBreakfast')}
          </button>
        )}
        {dayMeals.length ? (
          <div className="meal-list">{dayMeals.map((meal) => {
            const mealNutrition = sumNutrition(meal.items)
            const title = mealTitle(meal)
            const counting = meal.status === 'done'
            return (
              <article className={`meal-card status-${meal.status}`} key={meal.id}>
                <div className="meal-time"><strong>{meal.consumedAt && meal.consumedUtcOffsetMinutes !== undefined ? recordedClock(meal.consumedAt, meal.consumedUtcOffsetMinutes) : '—'}</strong><span>{t(`meal.${meal.type}` as const)}</span></div>
                {meal.thumb ? <img className="meal-thumb" src={meal.thumb} alt={title} loading="lazy" /> : <div className="meal-thumb meal-thumb-empty"><Utensils size={20} /></div>}
                <div className="meal-info">
                  <h3>{title}</h3>
                  {meal.status === 'done' && meal.nutritionSource && meal.nutritionSource !== 'reference' && <span className="status-badge source-mark"><Sparkles size={13} /> {t('nsource.short')}</span>}
                  {meal.photoPurgedAt && <span className="status-badge photo-mark">{t('diary.photoPurged')}</span>}
                  {meal.status !== 'done' && <span className={`status-badge status-${meal.status}`}>{meal.status === 'pending' ? <LoaderCircle size={13} /> : <TriangleAlert size={13} />} {t(`status.${meal.status}` as const)}</span>}
                  {meal.items.length > 0 && <p>{meal.items.map((item) => `${itemName(item, locale)}, ${item.grams} ${t('unit.g')}`).join(' · ')}</p>}
                  {counting && <div className="meal-macros"><span>{t('macro.pShort')} {amount(mealNutrition.protein)} {t('unit.g')}</span><span>{t('macro.fShort')} {amount(mealNutrition.fat)} {t('unit.g')}</span><span>{t('macro.cShort')} {amount(mealNutrition.carbs)} {t('unit.g')}</span></div>}
                </div>
                <div className="meal-kcal"><strong>{counting ? Math.round(mealNutrition.calories) : '-'}</strong><span>{t('unit.kcal')}</span></div>
                <div className="meal-actions">
                  <button className="icon-button" onClick={() => onEditMeal(meal)} aria-label={t('diary.editLabel', { name: title })}><PencilLine size={18} /></button>
                  {counting && meal.items.length > 0 && !readOnly && (
                    <button type="button" className="icon-button" data-testid="repeat-meal" onClick={() => onRepeatMeal(meal)}
                      aria-label={t('journal.repeatLabel', { name: title })}><Repeat2 size={18} /></button>
                  )}
                  <button className="delete-button" onClick={() => onDeleteMeal(meal)} aria-label={t('diary.deleteLabel', { name: title })}><Trash2 size={18} /></button>
                </div>
              </article>
            )
          })}</div>
        ) : (
          <div className="empty-diary"><div className="empty-diary-icon"><Camera size={30} /></div><h3>{t('diary.emptyTitle')}</h3><p>{t('diary.emptyBody')}</p><button className="button button-primary" onClick={onNewAnalysis}>{t('diary.emptyAction')}</button></div>
        )}
      </section>
      {!isToday && <button className="back-today" onClick={() => onDateChange(today)}><ArrowLeft size={16} /> {t('diary.backToday')}</button>}

      <section className="data-section">
        <div><span className="overline">{t('data.overline')}</span><h2>{t('data.title')}</h2><p>{t('data.body')}</p></div>
        <div className="data-actions">
          <label className="check-row export-photos"><input type="checkbox" checked={withPhotos} onChange={(event) => setWithPhotos(event.target.checked)} /> <span>{t('data.includePhotos')}</span></label>
          <button className="button button-outline" onClick={() => onExport(withPhotos)}><Download size={18} /> {t('data.export')}</button>
          <button className="button button-outline" onClick={() => importRef.current?.click()}><Upload size={18} /> {t('data.import')}</button>
          <label className="visually-hidden" htmlFor="tarelka-import">{t('data.import')}</label>
          <input id="tarelka-import" ref={importRef} className="visually-hidden" type="file" accept="application/json,.json" tabIndex={-1} onChange={(event) => { const file = event.target.files?.[0]; if (file) onImport(file); event.target.value = '' }} />
        </div>
      </section>
    </main>
  )
}
