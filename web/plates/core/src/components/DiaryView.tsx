import { useEffect, useState } from 'react'
import { ArrowLeft, ArrowRight, CalendarDays, Camera, ChevronLeft, ChevronRight, Download, Settings2, Trash2 } from 'lucide-react'
import { PRODUCT_MAP } from '@/data/foods'
import { nutrientCoverage } from '@/lib/coreExport'
import { energyShares, formatAmount, formatCalories, hasVisibleGap, formatDate, localDateKey, macroTargets, sumNutrition } from '@/lib/nutrition'
import { getPhoto } from '@/lib/photoStore'
import type { Goals, Meal } from '@/types/nutrition'

export default function DiaryView({
  meals,
  date,
  goals,
  onDateChange,
  onOpenGoals,
  onDeleteMeal,
  onNewAnalysis,
  onExport,
}: {
  meals: Meal[]
  date: string
  goals: Goals
  onDateChange: (date: string) => void
  onOpenGoals: () => void
  onDeleteMeal: (meal: Meal) => void
  onNewAnalysis: () => void
  onExport: () => void
}) {
  const dayMeals = meals.filter((meal) => meal.date === date).sort((a, b) => a.createdAt.localeCompare(b.createdAt))
  const items = dayMeals.flatMap((meal) => meal.items)
  const nutrition = sumNutrition(items)
  const coverage = nutrientCoverage(items, dayMeals.filter((meal) => !meal.items.length).length)
  const targets = macroTargets(goals)
  const shares = energyShares(nutrition)
  const completeMacros = coverage.protein.complete && coverage.fat.complete && coverage.carbs.complete
  const incomplete = hasVisibleGap(coverage)
  const remaining = goals.calories - nutrition.calories
  const caloriePercent = Math.max(0, Math.min(100, Math.round(nutrition.calories / goals.calories * 100)))
  const vegetables = dayMeals.flatMap((meal) => meal.items).reduce((sum, item) => sum + (item.productId && PRODUCT_MAP[item.productId]?.isVeg ? item.grams : 0), 0)
  const isToday = date === localDateKey()
  const [photoUrls, setPhotoUrls] = useState<Record<string, string>>({})

  useEffect(() => {
    let active = true
    const createdUrls: string[] = []
    const loadPhotos = async () => {
      const nextUrls: Record<string, string> = {}
      for (const meal of meals.filter((entry) => entry.date === date)) {
        if (!meal.photoId) continue
        try {
          const blob = await getPhoto(meal.photoId)
          if (!blob) continue
          const url = URL.createObjectURL(blob)
          if (!active) {
            URL.revokeObjectURL(url)
            continue
          }
          createdUrls.push(url)
          nextUrls[meal.id] = url
        } catch {
          // A diary entry remains available even if its photo is missing.
        }
      }
      if (active) setPhotoUrls(nextUrls)
    }
    void loadPhotos()
    return () => {
      active = false
      createdUrls.forEach((url) => URL.revokeObjectURL(url))
    }
  }, [date, meals])

  const moveDay = (direction: number) => {
    const current = new Date(`${date}T12:00:00`)
    current.setDate(current.getDate() + direction)
    onDateChange(localDateKey(current))
  }

  return (
    <main className="diary-page page-shell">
      <section className="page-intro diary-intro">
        <div><span className="overline">FOOD DIARY</span><h1>Your daily balance</h1><p>Saved meals and nutrition for the selected date.</p></div>
        <div className="diary-actions"><button className="button button-outline" onClick={onExport}><Download size={18} /> Export JSONL</button><button className="button button-outline" onClick={onOpenGoals}><Settings2 size={18} /> Set targets</button></div>
      </section>

      <div className="date-switcher">
        <button className="icon-button" onClick={() => moveDay(-1)} aria-label="Previous day"><ChevronLeft size={21} /></button>
        <div><CalendarDays size={18} /><strong>{formatDate(date)}</strong>{isToday && <span>Today</span>}</div>
        <button className="icon-button" onClick={() => moveDay(1)} aria-label="Next day"><ChevronRight size={21} /></button>
        {!isToday && <button className="today-button" onClick={() => onDateChange(localDateKey())}>Today</button>}
      </div>

      <section className="day-summary">
        <div className="calorie-ring" style={{ background: `conic-gradient(var(--lime-deep) ${coverage.calories.complete ? caloriePercent * 3.6 : 0}deg, var(--line-soft) 0deg)` }}>
          <div><strong>{coverage.calories.complete ? formatCalories(nutrition.calories) : '—'}</strong><span>of {goals.calories} kcal</span></div>
        </div>
        <div className="calorie-copy"><span className="overline">ENERGY</span><h2>{!coverage.calories.complete ? 'Incomplete entry' : remaining >= 0 ? `Remaining ${formatCalories(remaining)} kcal` : `Over target by ${formatCalories(Math.abs(remaining))} kcal`}</h2><p>{dayMeals.length && !coverage.calories.complete ? 'Check entries with no ingredients' : dayMeals.length ? `${dayMeals.length} ${dayMeals.length === 1 ? 'meal' : 'meals'} · ${caloriePercent}% of daily target` : 'Add the first meal of the day'}</p></div>
        <div className="summary-macros">
          {([['Protein', nutrition.protein, targets.protein, 'protein'], ['Fat', nutrition.fat, targets.fat, 'fat'], ['Carbohydrates', nutrition.carbs, targets.carbs, 'carbs']] as const).map(([label, value, target, color]) => (
            <div className="summary-macro" key={label}><div><span>{label}</span><strong>{coverage[color].complete ? formatAmount(value) : '—'} <small>/ {target} g</small></strong></div>{coverage[color].complete && <div className="macro-progress"><span className={color} style={{ width: `${Math.max(0, Math.min(100, value / (target || 1) * 100))}%` }} /></div>}<em>{completeMacros ? `${shares[color]}% of energy` : '—'}</em></div>
          ))}
        </div>
      </section>

      {dayMeals.length > 0 && incomplete && <p className="form-hint">A dash means data is missing. In older entries a zero may indicate a missing value.</p>}
      <section className="who-daily-strip" aria-label="More daily totals">
        <div><span>Fruit and vegetables</span><strong>{Math.round(vegetables)} <small>/ 400 g</small></strong><em>Includes foods marked as fruit or vegetables</em></div>
        <div><span>Fibre</span><strong>{coverage.fiber.complete ? formatAmount(nutrition.fiber) : '—'} <small>/ 25 g</small></strong><em>WHO adult guideline</em></div>
        <div><span>Salt</span><strong>{coverage.salt.complete ? formatAmount(nutrition.salt) : '—'} <small>/ &lt;5 g</small></strong><em>Estimated from meal ingredients</em></div>
        <div><span>Sugar</span><strong>{coverage.sugar.complete ? formatAmount(nutrition.sugar) : '—'} <small>g</small></strong><em>Total sugar, including free sugars</em></div>
      </section>

      <section className="meals-section">
        <div className="section-title-row"><div><h2>Meals</h2><p>This browser stores entries in localStorage and photos in IndexedDB</p></div><button className="button button-primary button-small" onClick={onNewAnalysis}><Camera size={17} /> New analysis</button></div>
        {dayMeals.length ? (
          <div className="meal-list">{dayMeals.map((meal) => {
            const mealNutrition = sumNutrition(meal.items)
            const mealCoverage = nutrientCoverage(meal.items)
            const mealImage = photoUrls[meal.id] ?? meal.image
            return (
              <article className="meal-card" key={meal.id}>
                <div className="meal-time"><strong>{new Date(meal.createdAt).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' })}</strong><span>{meal.type}</span></div>
                {mealImage ? <img className="meal-thumb" src={mealImage} alt={meal.name} /> : <div className="meal-thumb meal-thumb-empty"><ArrowRight size={20} /></div>}
                <div className="meal-info"><h3>{meal.name}</h3><p>{meal.items.map((item) => `${item.name}, ${item.grams} g`).join(' · ')}</p><div className="meal-macros"><span>P {mealCoverage.protein.complete ? formatAmount(mealNutrition.protein) : '—'} g</span><span>F {mealCoverage.fat.complete ? formatAmount(mealNutrition.fat) : '—'} g</span><span>C {mealCoverage.carbs.complete ? formatAmount(mealNutrition.carbs) : '—'} g</span></div></div>
                <div className="meal-kcal"><strong>{mealCoverage.calories.complete ? formatCalories(mealNutrition.calories) : '—'}</strong><span>kcal</span></div>
                <button className="delete-button" onClick={() => onDeleteMeal(meal)} aria-label={`Delete meal ${meal.name}`}><Trash2 size={18} /></button>
              </article>
            )
          })}</div>
        ) : (
          <div className="empty-diary"><div className="empty-diary-icon"><Camera size={30} /></div><h3>No entries yet</h3><p>Analyse a photo or add foods manually to see your daily totals here.</p><button className="button button-primary" onClick={onNewAnalysis}>Add first meal <ArrowRight size={18} /></button></div>
        )}
      </section>
      {date !== localDateKey() && <button className="back-today" onClick={() => onDateChange(localDateKey())}><ArrowLeft size={16} /> Back to today</button>}
    </main>
  )
}
