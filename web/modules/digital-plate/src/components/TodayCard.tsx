import { ChevronRight, Droplets } from 'lucide-react'
import { useI18n } from '@/i18n/context'
import type { Goals, Nutrition } from '@/types/nutrition'

/** "Today" summary on the main screen. */
export default function TodayCard({ nutrition, meals, goals, water, waterGoal, onOpen }: { nutrition: Nutrition; meals: number; goals: Goals; water: number; waterGoal: number; onOpen: () => void }) {
  const { t, amount } = useI18n()
  const kcal = Math.round(nutrition.calories)
  const percent = goals.calories > 0 ? Math.min(100, Math.round(kcal / goals.calories * 100)) : 0
  return (
    <button className="today-card" onClick={onOpen}>
      <span className="today-ring" style={{ background: `conic-gradient(var(--lime-deep) ${percent * 3.6}deg, var(--line-soft) 0deg)` }} aria-hidden="true"><span>{percent}%</span></span>
      <span className="today-copy">
        <span className="overline">{t('today.overline')}</span>
        <strong>{t('today.kcal', { kcal, goal: goals.calories })}</strong>
        <small>{meals ? t('today.macros', { count: meals, p: amount(nutrition.protein), f: amount(nutrition.fat), c: amount(nutrition.carbs) }) : t('today.empty')}</small>
      </span>
      <span className="today-water"><Droplets size={15} aria-hidden="true" /> {water}/{waterGoal} {t('unit.ml')}</span>
      <ChevronRight size={18} aria-hidden="true" />
    </button>
  )
}
