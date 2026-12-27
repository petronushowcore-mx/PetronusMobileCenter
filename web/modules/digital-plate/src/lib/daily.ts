import { getProduct } from '@/data/foods'
import type { Meal, MealItem, Settings } from '@/types/nutrition'
import { sumNutrition } from './nutrition'

/** Vegetables and fruit in grams: items marked as vegetables, optionally the whole produce category (setting). */
export const vegetableGrams = (items: MealItem[], settings: Pick<Settings, 'vegCountProduce'>) => items.reduce((sum, item) => {
  const product = getProduct(item.productId)
  const counts = product ? product.isVeg || (settings.vegCountProduce && product.category === 'produce') : false
  return sum + (counts ? item.grams : 0)
}, 0)

export type DayTotals = ReturnType<typeof dayTotals>

/** Counted totals of one day plus the WHO-style checks against the user's thresholds. */
export const dayTotals = (meals: Meal[], date: string, settings: Settings) => {
  const counted = meals.filter((meal) => meal.date === date && meal.status === 'done')
  const items = counted.flatMap((meal) => meal.items)
  const nutrition = sumNutrition(items)
  const vegetables = vegetableGrams(items, settings)
  return {
    counted,
    nutrition,
    vegetables,
    checks: {
      veg: vegetables >= settings.vegGoal,
      fiber: nutrition.fiber >= settings.fiberGoal,
      salt: nutrition.salt < settings.saltMax,
      sugar: nutrition.sugar <= settings.sugarMax,
    },
  }
}
