import { PRODUCT_MAP } from '@/data/foods'
import { clampGrams, enteredGrams, LIMITS } from '@/lib/validation'
import type { Dish, Goals, MealItem, Nutrition, Product } from '@/types/nutrition'

export const NUTRIENT_KEYS = ['calories', 'protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt'] as const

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

export const scaleNutrition = (nutrition: Nutrition, grams: number): Nutrition => {
  const safeGrams = Number.isFinite(grams) ? Math.min(LIMITS.maxGrams, Math.max(0, grams)) : 0
  const factor = safeGrams / 100
  return Object.fromEntries(
    NUTRIENT_KEYS.map((key) => [key, (Number.isFinite(nutrition[key]) ? nutrition[key] : 0) * factor]),
  ) as unknown as Nutrition
}

export const sumNutrition = (items: MealItem[]): Nutrition => items.reduce(
  (total, item) => {
    const scaled = scaleNutrition(item.nutrition, item.grams)
    NUTRIENT_KEYS.forEach((key) => { total[key] += scaled[key] })
    return total
  },
  emptyNutrition(),
)

export const createItem = (
  product: Product,
  grams = product.portion,
  source: MealItem['source'] = 'manual',
  id = `${product.id}-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
): MealItem => ({
  id,
  productId: product.id,
  name: product.name,
  grams: enteredGrams(grams),
  nutrition: product.nutrition,
  source,
})

// Round the whole serving once. Give the leftover grams to the largest
// fractional parts, keeping recipe order for ties.
const recipeWeights = (shares: number[], portion: number) => {
  const total = shares.reduce((sum, share) => sum + share, 0)
  if (shares.some(share => !Number.isFinite(share) || share <= 0)) return null
  const exact = shares.map(share => portion * share / total)
  const grams = exact.map(value => Math.max(LIMITS.minGrams, Math.floor(value)))
  const left = portion - grams.reduce((sum, value) => sum + value, 0)
  if (left < 0) return null
  const ranked = exact.map((value, index) => ({ index, fraction: Math.round((value - grams[index]) * 1e9) }))
  ranked.sort((a, b) => b.fraction - a.fraction || a.index - b.index)
  for (const { index } of ranked.slice(0, left)) grams[index] += 1
  return grams
}

const dishItems = (dish: Dish, portion: number, ids: string[] = []): MealItem[] => {
  const whole = (): MealItem[] => [{
    id: ids[0] ?? `${dish.id}-${Date.now()}`,
    name: dish.name,
    grams: portion,
    nutrition: dish.nutrition,
    source: 'recipe',
  }]
  if (!dish.recipe?.length) return whole()
  const grams = recipeWeights(dish.recipe.map(part => part.share), portion)
  if (!grams) return whole()
  const recipeItems = dish.recipe.map((part, index) =>
    createItem(PRODUCT_MAP[part.productId], grams[index], 'recipe', ids[index]))
  const recipeTotals = sumNutrition(recipeItems)
  const canReconcile = NUTRIENT_KEYS.every((key) => (
    dish.nutrition[key] === 0 || recipeTotals[key] > 0
  ))
  if (!canReconcile) return whole()

  // A recipe distributes nutrients across ingredients. Each nutrient total
  // uses reference values for the dish itself.
  return recipeItems.map((item) => {
    const nutrition = { ...item.nutrition }
    NUTRIENT_KEYS.forEach((key) => {
      const targetTotal = dish.nutrition[key] * portion / 100
      nutrition[key] = recipeTotals[key] > 0
        ? item.nutrition[key] * targetTotal / recipeTotals[key]
        : 0
    })
    return { ...item, nutrition }
  })
}

export const itemsFromDish = (dish: Dish, portionFactor = 1): MealItem[] => {
  const factor = Number.isFinite(portionFactor) ? Math.max(0.1, portionFactor) : 1
  return dishItems(dish, clampGrams(dish.portion * factor))
}

// Keep the original recipe only in the editor, never in the saved meal.
export type WeighedItem = { item: MealItem; scale: number; dish?: Dish }

export const portionScale = (portion: number, diameter: number) => Math.round(portion * 100) * diameter

export const weighItems = (items: MealItem[], scale: number): WeighedItem[] =>
  items.map((item) => ({ item, scale }))

const dishAtScale = (dish: Dish, scale: number, ids?: string[]) =>
  dishItems(dish, clampGrams(dish.portion * scale / portionScale(1, 27)), ids)

export const weighDish = (dish: Dish, scale: number): WeighedItem[] =>
  dishAtScale(dish, scale).map(item => ({ item, scale, dish }))

export const itemsAtScale = (entries: WeighedItem[], scale: number): MealItem[] => {
  const first = entries[0]
  if (first?.dish && first.scale !== scale && Number.isFinite(scale) && scale > 0) {
    return dishAtScale(first.dish, scale, entries.map(entry => entry.item.id))
  }
  return entries.map(({ item, scale: original }) => {
    if (original === scale || !Number.isFinite(original) || original <= 0 || !Number.isFinite(scale) || scale <= 0) return item
    return { ...item, grams: clampGrams(item.grams * scale / original) }
  })
}

// Freeze the visible recipe once on the first edit. Later changes retain
// each manually entered weight at its own scale, even after clipping.
export const editableItems = (entries: WeighedItem[], scale: number): WeighedItem[] =>
  entries[0]?.dish ? weighItems(itemsAtScale(entries, scale), scale) : entries

export const changeItemWeight = (entries: WeighedItem[], scale: number, id: string, value: number) => {
  const grams = enteredGrams(value)
  const shown = itemsAtScale(entries, scale).find(item => item.id === id)
  // A click at either limit must not replace the original portion or freeze a recipe.
  if (!shown || shown.grams === grams) return entries
  return editableItems(entries, scale).map(entry => entry.item.id === id
    ? { item: { ...entry.item, grams }, scale }
    : entry)
}

export const rescaleItems = (items: MealItem[], ratio: number): MealItem[] => {
  if (!Number.isFinite(ratio) || ratio <= 0 || ratio === 1) return items
  return items.map((item) => ({ ...item, grams: clampGrams(item.grams * ratio) }))
}

export const totalGrams = (items: MealItem[]) => items.reduce((sum, item) => sum + item.grams, 0)

export const macroTargets = (goals: Goals) => ({
  protein: Math.round(goals.calories * goals.proteinPercent / 100 / 4),
  fat: Math.round(goals.calories * goals.fatPercent / 100 / 9),
  carbs: Math.round(goals.calories * goals.carbsPercent / 100 / 4),
})

export const energyShares = (nutrition: Nutrition) => {
  const energy = [nutrition.protein * 4, nutrition.fat * 9, nutrition.carbs * 4]
  const total = energy.reduce((sum, value) => sum + value, 0)
  if (total === 0) return { protein: 0, fat: 0, carbs: 0 }
  const exact = energy.map((value) => value / total * 100)
  const shares = exact.map(Math.floor)
  const byRemainder = [0, 1, 2].sort((a, b) => (exact[b] - shares[b]) - (exact[a] - shares[a]))
  const remainder = 100 - shares.reduce((sum, value) => sum + value, 0)
  for (const index of byRemainder.slice(0, remainder)) shares[index] += 1
  return { protein: shares[0], fat: shares[1], carbs: shares[2] }
}

export const localDateKey = (date = new Date()) => {
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export const formatDate = (dateKey: string) => {
  const date = new Date(`${dateKey}T12:00:00`)
  return new Intl.DateTimeFormat('en-GB', { weekday: 'long', day: 'numeric', month: 'long' }).format(date)
}

export const formatAmount = (value: number) => {
  if (!Number.isFinite(value)) return '—'
  if (value > 0 && value < 0.1) return '<0,1'
  return value >= 100 ? Math.round(value).toString() : value.toFixed(1).replace('.0', '')
}

export const formatCalories = (value: number) =>
  Number.isFinite(value) && value >= 1 ? String(Math.round(value)) : formatAmount(value)

export const hasVisibleGap = (coverage: Record<keyof Nutrition, { complete: boolean }>) =>
  NUTRIENT_KEYS.some((key) => key !== 'saturatedFat' && !coverage[key].complete)

export const defaultMealType = (): 'Breakfast' | 'Lunch' | 'Dinner' | 'Snack' => {
  const hour = new Date().getHours()
  if (hour < 11) return 'Breakfast'
  if (hour < 16) return 'Lunch'
  if (hour < 22) return 'Dinner'
  return 'Snack'
}

export const checkImage = (file: File) => {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    throw new Error('Choose a JPG, PNG or WebP photo.')
  }
  if (!file.size || file.size > 12 * 1024 * 1024) {
    throw new Error('Choose a non-empty photo up to 12 MB.')
  }
}

export const resizeImage = async (file: File, maxSize = 1100): Promise<string> => {
  checkImage(file)
  const url = URL.createObjectURL(file)
  try {
    const image = new Image()
    image.src = url
    await image.decode()
    if (image.naturalWidth * image.naturalHeight > 40_000_000) {
      throw new Error('Choose a photo of up to 40 megapixels.')
    }
    const scale = Math.min(1, maxSize / Math.max(image.naturalWidth, image.naturalHeight))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(image.naturalWidth * scale))
    canvas.height = Math.max(1, Math.round(image.naturalHeight * scale))
    const context = canvas.getContext('2d')
    if (!context) throw new Error('The browser could not process the image')
    context.drawImage(image, 0, 0, canvas.width, canvas.height)
    return canvas.toDataURL('image/jpeg', .86)
  } finally {
    URL.revokeObjectURL(url)
  }
}
