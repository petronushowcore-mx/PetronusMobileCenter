import { useEffect, useRef, useState } from 'react'
import { AlertCircle, ArrowRight, Camera, Check, ChevronDown, CircleHelp, Images, LoaderCircle, Minus, PencilLine, Plus, Search, Sparkles, Trash2, Utensils, X } from 'lucide-react'
import { DISHES, isDishCode } from '@/data/foods'
import { dishName, itemName } from '@/data/localize'
import { useI18n } from '@/i18n/context'
import { energyShares, scaleNutrition, sumNutrition, totalGrams } from '@/lib/nutrition'
import { portionChips } from '@/lib/portions'
import { nutritionSourceOf } from '@/lib/source'
import { availableUnits, parseCount } from '@/lib/units'
import type { MealCorrectionPreview } from '@/recognition/mealCorrections'
import type { MealDictation, MealTranscriber } from '@/recognition/mealSpeech'
import type { RecognitionAlternative } from '@/recognition/types'
import type { AnalysisError, Draft } from '@/types/draft'
import { MEAL_TYPES, type Goals, type Meal, type MealItem, type MealType, type Nutrition, type Unit } from '@/types/nutrition'
import MealCorrectionPanel from './MealCorrectionPanel'
import TodayCard from './TodayCard'
import WeightInput from './WeightInput'

export const PORTIONS = [0.7, 1, 1.35] as const

export default function AnalysisView({
  draft,
  analyzing,
  error,
  pendingCount,
  onPhoto,
  onCapturePhoto,
  onPickPhoto,
  onSample,
  onAnalyze,
  onCancel,
  onAcceptReview,
  reviewItems,
  correctionSession,
  onApplyCorrection,
  dictate,
  transcribe,
  onPickAlternative,
  onOpenAdd,
  onPortionChange,
  onWeightChange,
  onRemove,
  onMealTypeChange,
  onConsumedDateChange,
  consumedTime,
  onConsumedTimeChange,
  onSave,
  onReset,
  meals,
  today,
  goals,
  water,
  waterGoal,
  onOpenDiary,
  onUnitChange,
  onCountChange,
}: {
  draft: Draft
  analyzing: boolean
  error: AnalysisError | null
  pendingCount: number
  onPhoto: (file: File) => void
  onCapturePhoto?: () => void
  onPickPhoto?: () => void
  onSample: () => void
  onAnalyze: () => void
  onCancel: () => void
  onAcceptReview: () => void
  reviewItems: MealItem[]
  correctionSession: number
  onApplyCorrection: (preview: MealCorrectionPreview) => void
  dictate?: MealDictation
  transcribe?: MealTranscriber
  onPickAlternative: (alternative: RecognitionAlternative) => void
  onOpenAdd: (tab: 'dish' | 'base' | 'custom', query?: string) => void
  onPortionChange: (portion: number) => void
  onWeightChange: (id: string, grams: number) => void
  onRemove: (id: string) => void
  onMealTypeChange: (type: MealType) => void
  onConsumedDateChange: (value: string) => void
  consumedTime: string
  onConsumedTimeChange: (value: string) => void
  onSave: () => void
  onReset: () => void
  meals: Meal[]
  today: { nutrition: Nutrition; meals: number }
  goals: Goals
  water: number
  waterGoal: number
  onOpenDiary: () => void
  onUnitChange: (id: string, unit: Unit) => void
  onCountChange: (id: string, count: number) => void
}) {
  const { t, locale, amount } = useI18n()
  const cameraRef = useRef<HTMLInputElement>(null)
  const galleryRef = useRef<HTMLInputElement>(null)
  const resultRef = useRef<HTMLElement>(null)
  const [dragging, setDragging] = useState(false)
  const { photo, items, dishCode, review } = draft
  const unmatchedFoodNames = draft.unmatchedFoods?.join(', ')
  const reviewName = review && (isDishCode(review.dishCode) ? dishName(review.dishCode, locale) : review.dishName)
  const preview = photo ?? draft.thumb
  const nutrition = sumNutrition(items)
  const weight = totalGrams(items)
  const shares = energyShares(nutrition)
  const hasResult = Boolean(dishCode) && !review
  const title = dishCode === 'provider' ? draft.dishLabel ?? t('analysis.providerDish') : dishCode ? dishName(dishCode, locale) : ''
  const fromProvider = items.some((item) => item.source === 'provider')
  const source = nutritionSourceOf(items)
  const correction = <MealCorrectionPanel key={correctionSession} items={review ? reviewItems : items} pendingNames={draft.unmatchedFoods} dictate={dictate} transcribe={transcribe} onApply={onApplyCorrection} />

  // On a phone the result column is below the photo: bring the answer (or the error) into view.
  const focusKey = `${hasResult}-${Boolean(review)}-${error?.key ?? ''}-${analyzing}-${draft.mealId ?? ''}`
  useEffect(() => {
    if (analyzing || (!hasResult && !review && !error)) return
    const node = resultRef.current
    if (!node || typeof node.scrollIntoView !== 'function') return
    const narrow = window.matchMedia?.('(max-width: 900px)').matches
    if (narrow) node.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'start' })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusKey])

  const acceptFile = (file?: File | null) => {
    if (file && file.type.startsWith('image/')) onPhoto(file)
  }

  const pickers = (
    <div className="picker-buttons">
      <button className="button button-primary" onClick={onCapturePhoto ?? (() => cameraRef.current?.click())} disabled={analyzing}><Camera size={19} /> {t('analysis.camera')}</button>
      <button className="button button-outline" onClick={onPickPhoto ?? (() => galleryRef.current?.click())} disabled={analyzing}><Images size={19} /> {t('analysis.gallery')}</button>
    </div>
  )

  const errorBlock = error && (
    <div className="inline-error" role="alert">
      <AlertCircle size={19} />
      <div>
        <strong>{t(`error.${error.key}.title` as const)}</strong>
        <p>{t(`error.${error.key}.body` as const)}{error.detailKey ? ` (${t(`error.detail.${error.detailKey}` as const)})` : ''}</p>
        <div className="inline-error-actions">
          {photo && error.key !== 'photo' && <button onClick={onAnalyze}>{t('analysis.retry')}</button>}
          <button onClick={() => onOpenAdd('dish')}>{t('analysis.pickDish')}</button>
        </div>
      </div>
    </div>
  )

  return (
    <main className="analysis-page page-shell">
      <section className="page-intro">
        <div>
          <span className="overline">{draft.mealId ? t('analysis.overlineEdit') : t('analysis.overline')}</span>
          <h1>{t('analysis.title')}</h1>
          <p>{t('analysis.subtitle')}</p>
        </div>
        {pendingCount > 0 && <div className="privacy-note"><LoaderCircle size={18} /><span>{t('analysis.pendingNote', { count: pendingCount })}</span></div>}
      </section>
      {!hasResult && !review && !analyzing && !draft.mealId && <TodayCard nutrition={today.nutrition} meals={today.meals} goals={goals} water={water} waterGoal={waterGoal} onOpen={onOpenDiary} />}

      <div className="analysis-grid">
        <section className="photo-workspace" aria-label={t('analysis.photoSection')}>
          {!preview ? (
            <div
              className={`upload-zone ${dragging ? 'dragging' : ''}`}
              onDragOver={(event) => { event.preventDefault(); setDragging(true) }}
              onDragLeave={() => setDragging(false)}
              onDrop={(event) => { event.preventDefault(); setDragging(false); acceptFile(event.dataTransfer.files[0]) }}
            >
              <div className="plate-illustration" aria-hidden="true">
                <div className="plate-ring"><Utensils size={42} strokeWidth={1.3} /></div>
                <span className="plate-dot dot-one" /><span className="plate-dot dot-two" /><span className="plate-dot dot-three" />
              </div>
              <h2>{t('analysis.uploadTitle')}</h2>
              <p>{t('analysis.uploadHint')}</p>
              {pickers}
              <span className="upload-caption">{t('analysis.uploadCaption')}</span>
              <button className="sample-link" onClick={onSample}>{t('analysis.sample')} <ArrowRight size={16} /></button>
            </div>
          ) : (
            <div className="photo-preview-wrap">
              <div className="photo-preview">
                <img src={preview} alt={t('analysis.photoAlt')} />
                <span className="photo-badge">{t('analysis.photoBadge')}</span>
                {analyzing && <div className="scan-line" aria-hidden="true" />}
              </div>
              <div className="photo-actions">
                {pickers}
                {photo && !hasResult && !review && (analyzing
                  ? <button className="button button-quiet" onClick={onCancel}><X size={18} /> {t('analysis.cancel')}</button>
                  : <button className="button button-primary analyze-button" aria-describedby="photo-processing" onClick={onAnalyze}><Sparkles size={18} /> {t('analysis.analyze')}</button>)}
              </div>
              {photo && !hasResult && !review && !analyzing && <p className="upload-caption" id="photo-processing">{t('analysis.photoProcessing')}</p>}
            </div>
          )}
          <label className="visually-hidden" htmlFor="tarelka-camera">{t('analysis.camera')}</label>
          <input id="tarelka-camera" ref={cameraRef} className="visually-hidden" type="file" accept="image/*" capture="environment" tabIndex={-1} onChange={(event) => { acceptFile(event.target.files?.[0]); event.target.value = '' }} />
          <label className="visually-hidden" htmlFor="tarelka-gallery">{t('analysis.gallery')}</label>
          <input id="tarelka-gallery" ref={galleryRef} className="visually-hidden" type="file" accept="image/jpeg,image/png,image/webp" tabIndex={-1} onChange={(event) => { acceptFile(event.target.files?.[0]); event.target.value = '' }} />
        </section>

        <section className="result-workspace" aria-live="polite" ref={resultRef} id="result">
          {analyzing ? (
            <div className="analysis-loading">
              <div className="loading-orbit"><LoaderCircle className="spin" size={34} /></div>
              <span className="overline">{t('analysis.loadingOverline')}</span>
              <h2>{t('analysis.loadingTitle')}</h2>
              <p>{t('analysis.loadingBody')}</p>
              <button className="button button-outline" onClick={onCancel}><X size={18} /> {t('analysis.cancel')}</button>
            </div>
          ) : review ? (
            <div className="review-panel">
              <span className="overline"><CircleHelp size={14} /> {t('review.overline')}</span>
              <h2>{t(review.usesReferencePortions ? 'review.referenceTitle' : 'review.title')}</h2>
              <p data-testid="review-body">
                {review.implausible && t('review.implausible')}
                {!review.implausible && review.usesReferencePortions && t('review.referencePortions', { name: reviewName ?? '' })}
                {!review.implausible && !review.usesReferencePortions && t('review.body', { name: reviewName ?? '', percent: Math.round(review.confidence * 100) })}
              </p>
              {reviewItems.length > 0 && <div className="review-visible-items" data-testid="review-visible-items">
                <strong>{t('review.visibleItems')}</strong>
                <ul>{reviewItems.map((item) => <li key={item.id}>{itemName(item, locale)} · {amount(item.grams)} {t('unit.g')}</li>)}</ul>
              </div>}
              {unmatchedFoodNames && <p className="review-note" data-testid="unmatched-foods">{t('review.unmatchedFoods', { items: unmatchedFoodNames })}</p>}
              {correction}
              <div className="review-actions">
                <button className="button button-primary" onClick={onAcceptReview}><Check size={18} /> {t('review.accept')}</button>
                <button className="button button-outline" onClick={() => onOpenAdd('dish')}><Search size={18} /> {t('review.search')}</button>
                <button className="button button-outline" onClick={() => onOpenAdd('base')}><PencilLine size={18} /> {t('review.manual')}</button>
              </div>
              {draft.alternatives.length > 0 && (
                <div className="alternatives"><span>{t('review.alternatives')}</span>{draft.alternatives.map((alternative) => (
                  <button key={`${alternative.code ?? ''}-${alternative.name}`} onClick={() => onPickAlternative(alternative)}>
                    {isDishCode(alternative.code) ? dishName(alternative.code, locale) : alternative.name}<small>{Math.round(alternative.confidence * 100)}%</small>
                  </button>
                ))}</div>
              )}
            </div>
          ) : hasResult ? (
            <div className="analysis-result">
              <div className="result-heading">
                <div>
                  <span className="overline">{dishCode === 'manual_meal' ? t('analysis.manualOverline') : t('analysis.resultOverline')}</span>
                  <h2>{title}</h2>
                </div>
                {draft.confidence !== undefined && fromProvider && <span className="confidence"><Sparkles size={14} /> {t('analysis.confidence', { percent: Math.round(draft.confidence * 100) })}</span>}
              </div>

              {source === 'reference' && isDishCode(dishCode) && dishCode !== 'manual_meal' && <p className="source-ref" data-testid="source-ref">{t('nsource.reference', { ref: DISHES[dishCode].source.ref === 'base' ? t('nsource.refBase') : DISHES[dishCode].source.ref })}</p>}
              {source !== 'reference' && <p className={`source-badge source-${source}`} data-testid="source-badge"><Sparkles size={14} /> {t(source === 'provider' ? 'nsource.providerNote' : 'nsource.mixedNote')}</p>}
              {(draft.originalStatus === 'review' || draft.originalStatus === 'failed') && <p className="review-note"><CircleHelp size={15} /> {t(draft.originalStatus === 'review' ? 'review.savedNotice' : 'review.failedNotice')}</p>}
              {unmatchedFoodNames && <p className="review-note" data-testid="unmatched-foods">{t('analysis.unmatchedFoods', { items: unmatchedFoodNames })}</p>}
              {dishCode !== 'manual_meal' && <button className="link-button" onClick={() => onOpenAdd('dish')}><Search size={16} /> {t('analysis.otherDish')}</button>}

              <div className="nutrition-hero">
                <div className="calorie-total"><strong>{Math.round(nutrition.calories)}</strong><span>{t('unit.kcal')}</span><small>{t(unmatchedFoodNames ? 'analysis.selectedPortion' : 'analysis.wholePortion', { grams: weight })}</small></div>
                <div className="macro-grid">
                  <div className="macro-tile protein"><span>{t('macro.protein')}</span><strong>{amount(nutrition.protein)} <small>{t('unit.g')}</small></strong><em>{t('analysis.energyShare', { percent: shares.protein })}</em></div>
                  <div className="macro-tile fat"><span>{t('macro.fat')}</span><strong>{amount(nutrition.fat)} <small>{t('unit.g')}</small></strong><em>{t('analysis.energyShare', { percent: shares.fat })}</em></div>
                  <div className="macro-tile carbs"><span>{t('macro.carbs')}</span><strong>{amount(nutrition.carbs)} <small>{t('unit.g')}</small></strong><em>{t('analysis.energyShare', { percent: shares.carbs })}</em></div>
                </div>
              </div>

              {dishCode !== 'manual_meal' && <div className="portion-panel">
                <div className="portion-row"><span>{t('analysis.portion')}</span><div className="portion-options">{PORTIONS.map((value) => (
                  <button key={value} className={draft.portion === value ? 'active' : ''} aria-pressed={draft.portion === value} onClick={() => onPortionChange(value)}>{draft.portion === value && <Check size={14} />}{t(`portion.${value === 1 ? 'normal' : value < 1 ? 'small' : 'large'}` as const)}</button>
                ))}</div></div>
                <p>{t('analysis.portionHint')}</p>
              </div>}

              <div className="ingredients-section">
                <div className="section-title-row"><div><h3>{t('analysis.ingredients')}</h3><span>{t('analysis.itemsCount', { count: items.length })}</span></div><button className="button button-small button-outline" onClick={() => onOpenAdd('base')}><Plus size={17} /> {t('analysis.add')}</button></div>
                {correction}
                <div className="ingredients-list">
                  {items.map((item) => {
                    const scaled = scaleNutrition(item.nutrition, item.grams)
                    const name = itemName(item, locale)
                    const units = availableUnits(item)
                    const unit = item.unit ?? 'g'
                    const chips = portionChips(meals, item)
                    return (
                      <div className="ingredient-row" key={item.id}>
                        <div className="ingredient-main"><div><strong>{name}</strong><span>{t(`source.${item.source}` as const)}{item.edited ? ` · ${t('source.edited')}` : ''}</span></div><strong className="ingredient-kcal">{Math.round(scaled.calories)} <small>{t('unit.kcal')}</small></strong></div>
                        {(units.length > 1 || unit !== 'g') && (
                          <div className="unit-row">
                            <div className="unit-switch" role="group" aria-label={t('units.label', { name })}>
                              {units.map((value) => <button key={value} className={unit === value ? 'active' : ''} aria-pressed={unit === value} onClick={() => onUnitChange(item.id, value)}>{t(`units.${value}` as const)}</button>)}
                            </div>
                            {unit !== 'g' && <label className="count-field"><WeightInput className="count-text" value={item.count ?? 1} decimal parse={parseCount} format={(value) => amount(value)} onCommit={(count) => onCountChange(item.id, count)} label={t('units.countLabel', { name, unit: t(`units.${unit}` as const) })} /><span>{t(`units.${unit}` as const)} = {item.grams} {t('unit.g')}</span></label>}
                          </div>
                        )}
                        <div className="chip-row" role="group" aria-label={t('chips.label', { name })}>
                          {chips.map((grams) => <button key={grams} className={`portion-chip ${item.grams === grams && unit === 'g' ? 'active' : ''}`} onClick={() => onWeightChange(item.id, grams)}>{grams} {t('unit.g')}</button>)}
                        </div>
                        <div className="weight-editor">
                          <button className="weight-button" aria-label={t('analysis.decrease', { name })} onClick={() => onWeightChange(item.id, item.grams - 10)}><Minus size={16} /></button>
                          <label><WeightInput value={item.grams} onCommit={(grams) => onWeightChange(item.id, grams)} label={t('analysis.weightLabel', { name })} /><span>{t('unit.g')}</span></label>
                          <button className="weight-button" aria-label={t('analysis.increase', { name })} onClick={() => onWeightChange(item.id, item.grams + 10)}><Plus size={16} /></button>
                          <input className="weight-range" type="range" min="1" max="600" step="5" value={Math.min(600, item.grams)} aria-label={t('analysis.sliderLabel', { name })} onChange={(event) => onWeightChange(item.id, Number(event.target.value))} />
                          <button className="delete-button" aria-label={t('analysis.removeLabel', { name })} onClick={() => onRemove(item.id)}><Trash2 size={17} /></button>
                        </div>
                      </div>
                    )
                  })}
                </div>
                {!items.length && <p>{t('analysis.allRemoved')}</p>}
              </div>

              <div className="extra-nutrients"><span>{t('nutrient.fiberShort')} <strong>{amount(nutrition.fiber)} {t('unit.g')}</strong></span><span>{t('nutrient.sugarShort')} <strong>{amount(nutrition.sugar)} {t('unit.g')}</strong></span><span>{t('nutrient.saltShort')} <strong>{amount(nutrition.salt)} {t('unit.g')}</strong></span></div>
              <label className="field-group">
                <span>{t('analysis.consumedDate')}</span>
                <input className="text-input" type="date" value={draft.date} onChange={(event) => onConsumedDateChange(event.target.value)} />
              </label>
              <label className="field-group">
                <span>{t('analysis.consumedTime')}</span>
                <input className="text-input" type="time" value={consumedTime} onChange={(event) => onConsumedTimeChange(event.target.value)} />
              </label>
              <div className="save-panel">
                <label><span>{t('analysis.mealType')}</span><span className="select-wrap"><select value={draft.mealType} onChange={(event) => onMealTypeChange(event.target.value as MealType)}>{MEAL_TYPES.map((type) => <option key={type} value={type}>{t(`meal.${type}` as const)}</option>)}</select><ChevronDown size={16} /></span></label>
                <button className="button button-primary" onClick={onSave} disabled={!items.length}>{draft.mealId ? t('analysis.saveChanges') : t('analysis.save')} <ArrowRight size={18} /></button>
              </div>
              {draft.mealId && <button className="link-button" onClick={onReset}><X size={16} /> {t('analysis.discardEdit')}</button>}
              <div className="save-bar" role="region" aria-label={t('savebar.label')}>
                <div className="save-bar-total"><strong>{Math.round(nutrition.calories)} {t('unit.kcal')}</strong><span>{t('macro.shortLine', { p: amount(nutrition.protein), f: amount(nutrition.fat), c: amount(nutrition.carbs) })}{source !== 'reference' ? ` · ${t('nsource.short')}` : ''}</span></div>
                <button className="button button-primary save-fab" onClick={onSave} disabled={!items.length}><Check size={18} /> {draft.mealId ? t('savebar.saveChanges') : t('savebar.save')}</button>
              </div>
              <p className="estimate-note"><AlertCircle size={15} /> {t('analysis.estimateNote')}</p>
            </div>
          ) : (
            <div className="result-empty">
              <span className="overline">{t('analysis.emptyOverline')}</span>
              <h2>{t('analysis.emptyTitle')}</h2>
              <div className="empty-feature"><span>01</span><div><strong>{t('analysis.feature1Title')}</strong><p>{t('analysis.feature1Body')}</p></div></div>
              <div className="empty-feature"><span>02</span><div><strong>{t('analysis.feature2Title')}</strong><p>{t('analysis.feature2Body')}</p></div></div>
              <div className="empty-feature"><span>03</span><div><strong>{t('analysis.feature3Title')}</strong><p>{t('analysis.feature3Body')}</p></div></div>
              <button className="manual-entry-button" onClick={() => onOpenAdd('dish')}><Search size={17} /> {t('analysis.manualEntry')}</button>
              {correction}
              {errorBlock}
            </div>
          )}
        </section>
      </div>
    </main>
  )
}
