import type { BodyLog, Goals, Meal, Nutrition } from '@/types/nutrition'
import { shiftDateKey, sumNutrition } from './nutrition'
import { waterForDay } from '@/storage/bodyStore'

export type DayStat = { date: string; calories: number; protein: number; fat: number; carbs: number; water?: number; weight?: number; meals: number }

export type Stats = {
  days: DayStat[]
  /** Averages over days that have at least one counted meal. */
  average: Pick<Nutrition, 'calories' | 'protein' | 'fat' | 'carbs'>
  loggedDays: number
  daysOverGoal: number
  water: { average: number; days: number }
  weight: { first?: number; last?: number; change?: number; points: number }
}

/** Day-by-day totals for the last `range` days ending with `today` (inclusive). Only counted (done) meals. */
export const buildStats = (meals: Meal[], body: BodyLog, goals: Goals, range: number, today: string): Stats => {
  const byDate = new Map<string, Meal[]>()
  for (const meal of meals) {
    if (meal.status !== 'done') continue
    const list = byDate.get(meal.date)
    if (list) list.push(meal)
    else byDate.set(meal.date, [meal])
  }
  const days: DayStat[] = []
  for (let offset = range - 1; offset >= 0; offset -= 1) {
    const date = shiftDateKey(today, -offset)
    const dayMeals = byDate.get(date) ?? []
    const total = sumNutrition(dayMeals.flatMap((meal) => meal.items))
    days.push({
      date,
      calories: Math.round(total.calories),
      protein: Math.round(total.protein),
      fat: Math.round(total.fat),
      carbs: Math.round(total.carbs),
      water: waterForDay(body, date) || undefined,
      weight: body.weight[date],
      meals: dayMeals.length,
    })
  }
  const logged = days.filter((day) => day.meals > 0)
  const avg = (key: 'calories' | 'protein' | 'fat' | 'carbs') => (logged.length ? Math.round(logged.reduce((sum, day) => sum + day[key], 0) / logged.length) : 0)
  const waterDays = days.filter((day) => (day.water ?? 0) > 0)
  const weights = days.filter((day) => typeof day.weight === 'number')
  const first = weights[0]?.weight
  const last = weights[weights.length - 1]?.weight
  return {
    days,
    average: { calories: avg('calories'), protein: avg('protein'), fat: avg('fat'), carbs: avg('carbs') },
    loggedDays: logged.length,
    daysOverGoal: logged.filter((day) => day.calories > goals.calories).length,
    water: { average: waterDays.length ? Math.round(waterDays.reduce((sum, day) => sum + (day.water ?? 0), 0) / waterDays.length) : 0, days: waterDays.length },
    weight: { first, last, change: first !== undefined && last !== undefined && weights.length > 1 ? Math.round((last - first) * 10) / 10 : undefined, points: weights.length },
  }
}
