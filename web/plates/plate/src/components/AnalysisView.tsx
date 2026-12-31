import { useRef, useState } from 'react'
import { AlertCircle, ArrowRight, Camera, Check, ChevronDown, HelpCircle, ImagePlus, LoaderCircle, Minus, Plus, RotateCcw, ShieldCheck, Sparkles, Trash2, Utensils } from 'lucide-react'
import { DISHES } from '@/data/foods'
import { MIN_DISH_CONFIDENCE } from '@/lib/analysis'
import { nutrientCoverage } from '@/lib/coreExport'
import { energyShares, formatAmount, formatCalories, hasVisibleGap, scaleNutrition, sumNutrition, totalGrams } from '@/lib/nutrition'
import { LIMITS } from '@/lib/validation'
import type { MealItem, Prediction } from '@/types/nutrition'

const inMcc = typeof window !== 'undefined' && ['plate.mcc.invalid', 'plate-core.mcc.invalid'].includes(window.location.hostname)

export type AnalysisStage = 'idle' | 'model' | 'recognizing'

type MealType = 'Breakfast' | 'Lunch' | 'Dinner' | 'Snack'

function WeightInput({ item, onChange }: { item: MealItem; onChange: (id: string, value: number) => void }) {
  const [draft, setDraft] = useState<string | null>(null)
  return (
    <label>
      <input
        type="number" min={LIMITS.minGrams} max={LIMITS.maxGrams} step="any"
        value={draft ?? item.grams}
        aria-label={`Weight in grams for ${item.name}`}
        onChange={(event) => {
          const field = event.currentTarget
          setDraft(field.value)
          if (field.value && field.validity.valid) onChange(item.id, field.valueAsNumber)
        }}
        onBlur={() => setDraft(null)}
        onKeyDown={(event) => {
          if (event.key === 'Enter') event.currentTarget.blur()
        }}
      />
      <span>g</span>
    </label>
  )
}

export default function AnalysisView({
  photo,
  items,
  dishId,
  predictions,
  analyzing,
  stage,
  progress,
  error,
  portion,
  plateSize,
  mealType,
  saving,
  photoLoading,
  editing,
  onPhoto,
  onSample,
  onAnalyze,
  onCancelAnalysis,
  onDishChange,
  onPortionChange,
  onPlateChange,
  onWeightChange,
  onRemove,
  onOpenAdd,
  onMealTypeChange,
  onSave,
}: {
  photo: string | null
  items: MealItem[]
  dishId: string | null
  predictions: Prediction[]
  analyzing: boolean
  stage: AnalysisStage
  progress: number
  error: string
  portion: number
  plateSize: number
  mealType: MealType
  saving: boolean
  photoLoading: boolean
  editing: boolean
  onPhoto: (file: File) => void
  onSample: () => void
  onAnalyze: () => void
  onCancelAnalysis: () => void
  onDishChange: (dishId: string) => void
  onPortionChange: (portion: number) => void
  onPlateChange: (size: number) => void
  onWeightChange: (id: string, grams: number) => void
  onRemove: (id: string) => void
  onOpenAdd: () => void
  onMealTypeChange: (type: MealType) => void
  onSave: () => void
}) {
  const inputRef = useRef<HTMLInputElement>(null)
  const [dragging, setDragging] = useState(false)
  const nutrition = sumNutrition(items)
  const coverage = nutrientCoverage(items)
  const weight = totalGrams(items)
  const shares = energyShares(nutrition)
  const completeMacros = coverage.protein.complete && coverage.fat.complete && coverage.carbs.complete
  const incomplete = hasVisibleGap(coverage)
  const dish = dishId ? DISHES[dishId] : null
  const confidence = predictions.find((prediction) => prediction.label === dishId)?.score ?? 0
  const uncertain = !analyzing && !dish && predictions.length > 0

  const acceptFile = (file?: File) => {
    if (file && !saving && !analyzing) onPhoto(file)
  }

  return (
    <main className="analysis-page page-shell">
      <section className="page-intro">
        <div>
          <span className="overline">NEW ANALYSIS</span>
          <h1>What’s on your plate?</h1>
          <p>{inMcc ? 'Add foods and their weights to estimate nutrition in PMC. You can attach a photo to your diary.' : 'Take a photo to get a suggested list of ingredients and a nutrition estimate.'}</p>
        </div>
        <div className="privacy-note"><ShieldCheck size={18} /><span>{inMcc ? 'Manual entry' : 'On-device analysis'}<br /><strong>{inMcc ? 'Your photo is optional' : 'The first model download requires a connection'}</strong></span></div>
      </section>

      <div className="analysis-grid">
        <section className="photo-workspace" aria-label="Meal photo">
          {!photo ? (
            <div
              className={`upload-zone ${dragging ? 'dragging' : ''}`}
              onDragOver={(event) => { event.preventDefault(); setDragging(true) }}
              onDragLeave={() => setDragging(false)}
              onDrop={(event) => { event.preventDefault(); setDragging(false); acceptFile(event.dataTransfer.files[0]) }}
            >
              {inMcc && !dishId && <button className="button button-primary" onClick={onOpenAdd}><Plus size={17} /> Add food without a photo</button>}
              <div className="plate-illustration" aria-hidden="true">
                <div className="plate-ring"><Utensils size={42} strokeWidth={1.3} /></div>
                <span className="plate-dot dot-one" /><span className="plate-dot dot-two" /><span className="plate-dot dot-three" />
              </div>
              <h2>{inMcc ? 'Attach a photo' : 'Upload a food photo'}</h2>
              <p>Take the photo from above in good light. Try to fit the whole plate in the frame.</p>
              <button className={inMcc ? "button button-outline" : "button button-primary"} onClick={() => inputRef.current?.click()}><Camera size={19} /> Choose photo</button>
              <span className="upload-caption">JPG, PNG or WebP · your photo stays on this device. {inMcc ? 'Add ingredients manually. Photo identification requires the standalone browser edition.' : 'The first analysis downloads the model separately.'}</span>
              {!items.length && <button className="sample-link" onClick={onSample}>View the Caesar salad example <ArrowRight size={16} /></button>}
            </div>
          ) : (
            <div className="photo-preview-wrap">
              <div className="photo-preview">
                <img src={photo} alt="Uploaded meal" />
                <span className="photo-badge"><ShieldCheck size={14} /> Local photo</span>
                {analyzing && <div className="scan-line" aria-hidden="true" />}
              </div>
              <div className="photo-actions">
                {analyzing ? (
                  <button className="button button-quiet" onClick={onCancelAnalysis}>Stop recognition</button>
                ) : (
                  <button className="button button-quiet" onClick={() => inputRef.current?.click()} disabled={saving}><RotateCcw size={17} /> Change photo</button>
                )}
                {!inMcc && !items.length && !analyzing && <button className="button button-primary" onClick={onAnalyze} disabled={saving || photoLoading}><Sparkles size={18} /> Identify dish</button>}
              </div>
            </div>
          )}
          <input ref={inputRef} className="visually-hidden" type="file" accept="image/jpeg,image/png,image/webp" capture="environment" onChange={(event) => { acceptFile(event.target.files?.[0]); event.target.value = '' }} />

          {photo && !items.length && !analyzing && (
            <div className="photo-tip"><ImagePlus size={20} /><p><strong>One estimate per photo.</strong> For a better estimate, include an object of known size and check the weight after analysis.</p></div>
          )}
        </section>

        <section className="result-workspace" aria-live="polite">
          {photoLoading && <p role="status">Opening photo…</p>}
          {error && <div className="inline-error" role="alert"><AlertCircle size={19} /><div><strong>Could not finish</strong><p>{error}</p>{!inMcc && photo && !analyzing && !dish && <button onClick={onAnalyze} disabled={photoLoading}>Try again</button>}</div></div>}
          {analyzing ? (
            <div className="analysis-loading">
              <div className="loading-orbit"><LoaderCircle className="spin" size={34} /></div>
              <span className="overline">FOOD-101 MODEL</span>
              <h2>{stage === 'model' ? 'Preparing the model' : 'Identifying your meal'}</h2>
              <p>{stage === 'model' ? 'The first run downloads about 60 MB from an external host. The browser then caches the model.' : 'Comparing the photo with 101 food categories. This usually takes a few seconds.'}</p>
              {stage === 'model' && progress > 0 && <div className="download-progress"><div className="progress-track"><span style={{ width: `${progress}%` }} /></div><strong>{progress}%</strong></div>}
            </div>
          ) : dish ? (
            <div className="analysis-result">
              <div className="result-heading">
                <div>
                  <span className="overline">{dishId === 'manual_meal' ? 'MANUAL ENTRY' : 'ANALYSIS RESULT'}</span>
                  <h2>{dish.name}</h2>
                </div>
                {predictions.length > 0 && <span className={`confidence ${confidence < MIN_DISH_CONFIDENCE ? 'low' : ''}`}><Sparkles size={14} /> {Math.round(confidence * 100)}%{confidence < MIN_DISH_CONFIDENCE ? ' · your selection' : ' match'}</span>}
              </div>

              {predictions.some((prediction) => prediction.label !== dishId) && (
                <div className="alternatives"><span>Wrong dish?</span>{predictions.filter((prediction) => prediction.label !== dishId).map((prediction) => DISHES[prediction.label] && <button key={prediction.label} onClick={() => onDishChange(prediction.label)}>{DISHES[prediction.label].name}<small>{Math.round(prediction.score * 100)}%</small></button>)}</div>
              )}

              <div className="nutrition-hero">
                <div className="calorie-total"><strong>{coverage.calories.complete ? formatCalories(nutrition.calories) : '—'}</strong><span>kcal</span><small>{items.length ? `whole portion · ${weight.toLocaleString('en-GB', { useGrouping: false, maximumFractionDigits: 8 })} g` : 'No ingredients'}</small></div>
                <div className="macro-grid">
                  <div className="macro-tile protein"><span>Protein</span><strong>{coverage.protein.complete ? formatAmount(nutrition.protein) : '—'} <small>g</small></strong><em>{completeMacros ? `${shares.protein}% of energy` : '—'}</em></div>
                  <div className="macro-tile fat"><span>Fat</span><strong>{coverage.fat.complete ? formatAmount(nutrition.fat) : '—'} <small>g</small></strong><em>{completeMacros ? `${shares.fat}% of energy` : '—'}</em></div>
                  <div className="macro-tile carbs"><span>Carbohydrates</span><strong>{coverage.carbs.complete ? formatAmount(nutrition.carbs) : '—'} <small>g</small></strong><em>{completeMacros ? `${shares.carbs}% of energy` : '—'}</em></div>
                </div>
              </div>

              {dishId !== 'manual_meal' && <div className="portion-panel">
                <div className="portion-row"><span>Portion size</span><div className="portion-options">{[[.7, 'Small'], [1, 'Regular'], [1.35, 'Large']].map(([value, label]) => <button key={String(value)} className={portion === value ? 'active' : ''} onClick={() => onPortionChange(Number(value))}>{portion === value && <Check size={14} />}{label}</button>)}</div></div>
                <label className="plate-select"><span>Plate diameter</span><span className="select-wrap"><select value={plateSize} onChange={(event) => onPlateChange(Number(event.target.value))}><option value="21">21 cm</option><option value="24">24 cm</option><option value="27">27 cm</option><option value="30">30 cm</option></select><ChevronDown size={16} /></span></label>
                <p>Scaling preserves your changes. The weight is an estimate. Volume is not measured.</p>
              </div>}

              <div className="ingredients-section">
                <div className="section-title-row"><div><h3>Ingredients</h3><span>{items.length} {items.length === 1 ? 'item' : 'items'} · adjust the weight as needed</span></div><button className="button button-small button-outline" onClick={onOpenAdd}><Plus size={17} /> Add</button></div>
                <div className="ingredients-list">
                  {items.map((item) => {
                    const scaled = scaleNutrition(item.nutrition, item.grams)
                    return (
                      <div className="ingredient-row" key={item.id}>
                        <div className="ingredient-main"><div><strong>{item.name}</strong><span>{item.source === 'custom' ? 'Custom food' : item.source === 'manual' ? 'Added manually' : item.productId ? 'Typical ingredient' : 'Whole dish'}</span></div><strong className="ingredient-kcal">{formatCalories(scaled.calories)} <small>kcal</small></strong></div>
                        <div className="weight-editor">
                          <button className="weight-button" aria-label={`Reduce weight of ${item.name}`} onClick={() => onWeightChange(item.id, item.grams - 10)}><Minus size={16} /></button>
                          <WeightInput item={item} onChange={onWeightChange} />
                          <button className="weight-button" aria-label={`Increase weight of ${item.name}`} onClick={() => onWeightChange(item.id, item.grams + 10)}><Plus size={16} /></button>
                          <input className="weight-range" type="range" min={LIMITS.minGrams} max={LIMITS.maxGrams} step="1" value={item.grams} aria-label={`Adjust weight with slider for ${item.name}`} onChange={(event) => onWeightChange(item.id, Number(event.target.value))} />
                          <button className="delete-button" aria-label={`Remove ${item.name}`} onClick={() => onRemove(item.id)}><Trash2 size={17} /></button>
                        </div>
                      </div>
                    )
                  })}
                </div>
                {!items.length && <p>All items removed. Add a food manually.</p>}
              </div>

              <div className="extra-nutrients"><span>Fibre <strong>{coverage.fiber.complete ? formatAmount(nutrition.fiber) : '—'} g</strong></span><span>Sugar <strong>{coverage.sugar.complete ? formatAmount(nutrition.sugar) : '—'} g</strong></span><span>Salt <strong>{coverage.salt.complete ? formatAmount(nutrition.salt) : '—'} g</strong></span></div>
              {items.length > 0 && incomplete && <p className="estimate-note">A dash means there is not enough data to calculate this value.</p>}
              <div className="save-panel"><label><span>Meal</span><span className="select-wrap"><select value={mealType} onChange={(event) => onMealTypeChange(event.target.value as MealType)}><option>Breakfast</option><option>Lunch</option><option>Dinner</option><option>Snack</option></select><ChevronDown size={16} /></span></label><button className="button button-primary" onClick={onSave} disabled={!items.length || saving || photoLoading}>{saving ? <LoaderCircle className="spin" size={18} /> : null}{saving ? 'Saving' : editing ? 'Save changes' : 'Save to diary'} {!saving && <ArrowRight size={18} />}</button></div>
              <p className="estimate-note"><AlertCircle size={15} /> Totals come from the reference values for the dish. A typical recipe distributes them across ingredients. Actual values can vary.</p>
            </div>
          ) : uncertain ? (
            <div className="uncertain-result">
              <HelpCircle size={34} />
              <span className="overline">CONFIRM YOUR DISH</span>
              <h2>The model is unsure about this dish</h2>
              <p>Best match {Math.round(predictions[0].score * 100)}%, below the threshold of {Math.round(MIN_DISH_CONFIDENCE * 100)}%. No calories were added automatically.</p>
              <div className="uncertain-options">
                {predictions.map((prediction) => DISHES[prediction.label] && <button key={prediction.label} onClick={() => onDishChange(prediction.label)}><span>This is {DISHES[prediction.label].name}</span><small>{Math.round(prediction.score * 100)}%</small></button>)}
              </div>
              <p className="uncertain-limit">The model knows 101 Food-101 categories and cannot reliably identify non-food objects. Select a match only if it is correct.</p>
              <button className="button button-outline" onClick={onOpenAdd}><Plus size={17} /> Enter ingredients manually</button>
            </div>
          ) : (
            <div className="result-empty">
              <span className="overline">WHAT YOU GET</span>
              <h2>An estimate you can adjust</h2>
              <div className="empty-feature"><span>01</span><div><strong>Dish and possible matches</strong><p>You can confirm a match when confidence is low.</p></div></div>
              <div className="empty-feature"><span>02</span><div><strong>Weight, calories and macros</strong><p>Values update after each change.</p></div></div>
              <div className="empty-feature"><span>03</span><div><strong>Diary and daily targets</strong><p>Log meals and track your daily balance.</p></div></div>
              {(!inMcc || photo) && <button className="manual-entry-button" onClick={onOpenAdd}><Plus size={17} /> Add food without a photo</button>}
            </div>
          )}
        </section>
      </div>
    </main>
  )
}
