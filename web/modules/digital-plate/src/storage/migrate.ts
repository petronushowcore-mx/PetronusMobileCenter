import { DISHES } from '@/data/foods'
import { own, table } from '@/lib/table'
import { emptyNutrition } from '@/lib/nutrition'
import type { Meal, MealItem, MealType } from '@/types/nutrition'
import { legacyMealSchema, mealSchema } from './schema'

const LEGACY_TYPES: Record<string, MealType> = table({ 'Breakfast': 'breakfast', 'Lunch': 'lunch', 'Dinner': 'dinner', 'Snack': 'snack' })
const DISH_BY_NAME: Record<string, string> = table(Object.fromEntries(Object.values(DISHES).map((dish) => [dish.name, dish.id])))

export type MigratedMeal = Meal & { legacyImage?: string }

/** In v2, meal types use codes and photos move to separate storage. The browser builds thumbnails. */
export const migrateLegacyMeal = (raw: unknown): MigratedMeal | null => {
  const parsed = legacyMealSchema.safeParse(raw)
  if (!parsed.success) return null
  const legacy = parsed.data
  const type = own(LEGACY_TYPES, legacy.type) ?? (['breakfast', 'lunch', 'dinner', 'snack'].includes(legacy.type) ? legacy.type as MealType : 'snack')
  const dishCode = own(DISH_BY_NAME, legacy.name) ?? (legacy.name === 'Meal' || !legacy.name ? 'manual_meal' : 'provider')
  const items: MealItem[] = legacy.items.map((item) => {
    const wholeDish = !item.productId && item.name ? own(DISH_BY_NAME, item.name) : undefined
    const source: MealItem['source'] = item.source === 'manual' || item.source === 'custom' || item.source === 'recipe' ? item.source : 'manual'
    return {
      id: item.id,
      productId: item.productId,
      dishCode: wholeDish,
      label: item.productId || wholeDish ? undefined : item.name,
      grams: item.grams,
      nutrition: { ...emptyNutrition(), ...item.nutrition },
      source,
    }
  })
  const meal: MigratedMeal = {
    id: legacy.id,
    date: legacy.date,
    createdAt: legacy.createdAt,
    type,
    dishCode,
    dishLabel: dishCode === 'provider' ? legacy.name : undefined,
    items,
    confidence: legacy.confidence,
    status: 'done',
  }
  const check = mealSchema.safeParse(meal)
  if (!check.success) return null
  return legacy.image?.startsWith('data:image/') ? { ...check.data, legacyImage: legacy.image } : check.data
}

/**
 * v1 photo move, merged into the CURRENT diary: only records that still carry the legacy image take the moved version,
 * so a meal saved or edited meanwhile is never overwritten by the migration snapshot.
 */
export const applyLegacyMoves = (current: MigratedMeal[], moved: Map<string, MigratedMeal>): MigratedMeal[] => current.map((meal) => {
  if (!meal.legacyImage) return meal
  const { legacyImage: _legacyImage, ...rest } = meal
  void _legacyImage
  return moved.get(meal.id) ?? rest
})
