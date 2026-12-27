import { getProduct } from '@/data/foods'
import type { Meal, MealItem } from '@/types/nutrition'

const round5 = (value: number) => Math.max(5, Math.round(value / 5) * 5)

const itemKey = (item: Pick<MealItem, 'productId' | 'dishCode' | 'myProductId' | 'label'>) =>
  item.productId ? `p:${item.productId}` : item.dishCode ? `d:${item.dishCode}` : item.myProductId ? `m:${item.myProductId}` : item.label ? `l:${item.label.toLowerCase()}` : ''

/** Grams this user most often logs for the same food (from the diary), most frequent first. */
export const frequentGrams = (meals: Meal[], item: MealItem, limit = 2): number[] => {
  const key = itemKey(item)
  if (!key) return []
  const counts = new Map<number, number>()
  for (const meal of meals) {
    if (meal.status !== 'done') continue
    for (const entry of meal.items) if (itemKey(entry) === key) counts.set(entry.grams, (counts.get(entry.grams) ?? 0) + 1)
  }
  return [...counts.entries()].sort((a, b) => b[1] - a[1] || a[0] - b[0]).slice(0, limit).map(([grams]) => grams)
}

/** Up to 4 portion chips: the user's frequent weights first, then half / one / one and a half standard portions. */
export const portionChips = (meals: Meal[], item: MealItem, max = 4): number[] => {
  const base = getProduct(item.productId)?.portion ?? (item.grams > 0 ? item.grams : 100)
  const defaults = [round5(base / 2), round5(base), round5(base * 1.5), round5(base * 2)]
  const chips: number[] = []
  for (const grams of [...frequentGrams(meals, item), ...defaults]) {
    if (grams > 0 && grams <= 3000 && !chips.includes(grams)) chips.push(grams)
    if (chips.length >= max) break
  }
  return chips
}
