import { getDish, getProduct } from '@/data/foods'
import type { Dish, Goals, MealItem, MealType, Nutrition, Product } from '@/types/nutrition'

export const emptyNutrition = (): Nutrition => ({
  calories: 0,
  protein: 0,
  fat: 0,
  carbs: 0,
  fiber: 0,
  sugar: 0,
  saturatedFat: 0,
  salt: 0,
})

export const NUTRIENT_KEYS = Object.keys(emptyNutrition()) as (keyof Nutrition)[]

export const scaleNutrition = (nutrition: Nutrition, grams: number): Nutrition => {
  const factor = Math.max(0, grams) / 100
  const result = emptyNutrition()
  for (const key of NUTRIENT_KEYS) result[key] = (nutrition[key] ?? 0) * factor
  return result
}

export const sumNutrition = (items: MealItem[]): Nutrition => items.reduce(
  (total, item) => {
    const scaled = scaleNutrition(item.nutrition, item.grams)
    for (const key of NUTRIENT_KEYS) total[key] += scaled[key]
    return total
  },
  emptyNutrition(),
)

let counter = 0
export const newId = (prefix: string) => {
  counter += 1
  return `${prefix}-${Date.now().toString(36)}-${counter.toString(36)}-${Math.random().toString(36).slice(2, 6)}`
}

export const createItem = (product: Product, grams = product.portion, source: MealItem['source'] = 'manual'): MealItem => ({
  id: newId(product.id),
  productId: product.id,
  grams: clampGrams(grams),
  nutrition: product.nutrition,
  source,
})

export const itemsFromDish = (dish: Dish, portionFactor = 1): MealItem[] => {
  const portion = Math.round(dish.portion * portionFactor)
  if (!dish.recipe?.length) {
    return [{ id: newId(dish.id), dishCode: dish.id, grams: clampGrams(portion), nutrition: dish.nutrition, source: 'recipe' }]
  }
  return dish.recipe.flatMap((part) => {
    const product = getProduct(part.productId)
    return product ? [createItem(product, Math.max(1, Math.round(portion * part.share)), 'recipe')] : []
  })
}

export const dishItems = (dishCode: string, portionFactor = 1) => { const dish = getDish(dishCode); return dish ? itemsFromDish(dish, portionFactor) : [] }

/** Portion change scales only items the user did not edit by hand; deleted and added items stay as they are. */
export const rescaleItems = (items: MealItem[], fromFactor: number, toFactor: number): MealItem[] => {
  if (fromFactor <= 0 || fromFactor === toFactor) return items
  const ratio = toFactor / fromFactor
  return items.map((item) => item.edited || item.source === 'manual' || item.source === 'custom'
    ? item
    : { ...item, grams: clampGrams(Math.round(item.grams * ratio)) })
}

/** Dish change replaces only the items that came from the previous dish/recipe/provider; manual, custom and hand-edited items stay. */
export const replaceDishItems = (items: MealItem[], next: MealItem[]): MealItem[] => [
  ...next,
  ...items.filter((item) => item.edited || item.source === 'manual' || item.source === 'custom'),
]

export const MAX_GRAMS = 3000
export const clampGrams = (value: number) => Math.min(MAX_GRAMS, Math.max(1, Math.round(value)))

/** Parses typed grams. Only whole positive numbers; empty or junk returns null (the field keeps the previous value). */
export const parseGrams = (text: string): number | null => {
  const trimmed = text.trim()
  if (!/^\d{1,5}$/.test(trimmed)) return null
  const value = Number(trimmed)
  if (value < 1) return null
  return Math.min(MAX_GRAMS, value)
}

export const totalGrams = (items: MealItem[]) => items.reduce((sum, item) => sum + item.grams, 0)

export const macroTargets = (goals: Goals) => ({
  protein: Math.round(goals.calories * goals.proteinPercent / 100 / 4),
  fat: Math.round(goals.calories * goals.fatPercent / 100 / 9),
  carbs: Math.round(goals.calories * goals.carbsPercent / 100 / 4),
})

export const energyShares = (nutrition: Nutrition) => {
  const proteinKcal = nutrition.protein * 4
  const fatKcal = nutrition.fat * 9
  const carbsKcal = nutrition.carbs * 4
  const total = proteinKcal + fatKcal + carbsKcal || 1
  return {
    protein: Math.round(proteinKcal / total * 100),
    fat: Math.round(fatKcal / total * 100),
    carbs: Math.round(carbsKcal / total * 100),
  }
}

/** Recipe energy per 100 g (used by the calibration test). */
export const recipeKcalPer100 = (dish: Dish) => {
  if (!dish.recipe?.length) return dish.nutrition.calories
  const share = dish.recipe.reduce((sum, part) => sum + part.share, 0)
  return dish.recipe.reduce((sum, part) => sum + part.share * (getProduct(part.productId)?.nutrition.calories ?? 0), 0) / share
}

export const localDateKey = (date = new Date()) => {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export const shiftDateKey = (dateKey: string, days: number) => {
  const date = new Date(`${dateKey}T12:00:00`)
  date.setDate(date.getDate() + days)
  return localDateKey(date)
}

export const defaultMealType = (date = new Date()): MealType => {
  const hour = date.getHours()
  if (hour < 11) return 'breakfast'
  if (hour < 16) return 'lunch'
  if (hour < 22) return 'dinner'
  return 'snack'
}
