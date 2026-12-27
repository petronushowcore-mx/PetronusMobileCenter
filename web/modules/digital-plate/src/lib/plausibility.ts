import type { Nutrition } from '@/types/nutrition'

/** Per 100 g: protein + fat + carbs cannot exceed 100 g (small rounding allowance). */
export const MAX_MACRO_GRAMS = 100.5
/** Energy check against 4/9/4 kcal per gram: within 25% or 20 kcal (fibre, alcohol and rounding move real labels a little). */
export const ENERGY_TOLERANCE = 0.25
export const ENERGY_SLACK_KCAL = 20

export const atwaterKcal = (n: Pick<Nutrition, 'protein' | 'fat' | 'carbs'>) => 4 * n.protein + 9 * n.fat + 4 * n.carbs

/** Physically possible values per 100 g? Used for provider and scanner answers: impossible ones go to review instead of being counted. */
export const isPlausibleNutrition = (n: Pick<Nutrition, 'calories' | 'protein' | 'fat' | 'carbs'>): boolean => {
  if (n.protein + n.fat + n.carbs > MAX_MACRO_GRAMS) return false
  const expected = atwaterKcal(n)
  return Math.abs(n.calories - expected) <= Math.max(ENERGY_TOLERANCE * expected, ENERGY_SLACK_KCAL)
}
