import type { MealItem, NutritionSource } from '@/types/nutrition'

/** provider - every number is the provider's estimate; mixed - partly; reference - tables, labels or the user. */
export const nutritionSourceOf = (items: Pick<MealItem, 'source'>[]): NutritionSource => {
  if (!items.length) return 'reference'
  const fromProvider = items.filter((item) => item.source === 'provider').length
  if (!fromProvider) return 'reference'
  return fromProvider === items.length ? 'provider' : 'mixed'
}
