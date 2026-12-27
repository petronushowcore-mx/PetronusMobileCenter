import type { Goals, Nutrition } from '@/types/nutrition'

export const LIMITS = {
  minGrams: 1,
  maxGrams: 3000,
  minCalories: 800,
  maxCalories: 10000,
  maxCaloriesPer100: 1500,
  maxNutrientPer100: 1000,
  maxFoodNameLength: 120,
} as const

export const isFiniteInRange = (value: number, min: number, max: number) => (
  Number.isFinite(value) && value >= min && value <= max
)

export const enteredGrams = (value: number) => Number.isFinite(value)
  ? Math.min(LIMITS.maxGrams, Math.max(LIMITS.minGrams, value))
  : LIMITS.minGrams

// Only computed portion sizes are rounded to whole grams.
export const clampGrams = (value: number) => Math.round(enteredGrams(value))

export const goalsError = (goals: Goals): string | null => {
  const values = [goals.calories, goals.proteinPercent, goals.fatPercent, goals.carbsPercent]
  if (values.some((value) => !Number.isFinite(value))) return 'All fields must contain finite numbers'
  if (!isFiniteInRange(goals.calories, LIMITS.minCalories, LIMITS.maxCalories)) {
    return 'Enter a target between 800 and 10,000 kcal'
  }
  const percentages = [goals.proteinPercent, goals.fatPercent, goals.carbsPercent]
  if (percentages.some((value) => !isFiniteInRange(value, 0, 100))) {
    return 'Each macronutrient must supply between 0 and 100%'
  }
  const sum = percentages.reduce((total, value) => total + value, 0)
  if (!isFullShare(sum)) return `Macronutrients currently total ${Number(sum.toFixed(8))}%. They must add up to exactly 100%.`
  return null
}

export const isFullShare = (sum: number) => Math.abs(sum - 100) <= 1e-8

// Recipe items are calibrated by the dish. These checks only apply to new values
// entered per 100 g, not to legacy records or per-100-ml labels.
export const customFoodError = (nutrition: Nutrition): string | null => {
  const { calories, protein, fat, carbs, sugar, fiber, saturatedFat, salt } = nutrition
  const amounts = [protein, fat, carbs, sugar, fiber, saturatedFat, salt]
  if (amounts.some((amount) => !isFiniteInRange(amount, 0, 100)) || protein + fat + carbs > 100 + 1e-8) {
    return 'Check the values per 100 g. Protein, fat and carbohydrates cannot total more than 100 g.'
  }
  if (!isFiniteInRange(calories, 0, 900)) return 'Check the calories per 100 g.'
  const estimate = 4 * (protein + carbs) + 9 * fat
  if (estimate > calories + Math.max(10, calories * 0.2)) {
    return 'Calories are well below the estimate based on macronutrients. Check the numbers on the packaging.'
  }
  return null
}
