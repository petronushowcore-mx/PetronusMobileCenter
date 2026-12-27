import { getProduct } from '@/data/foods'
import type { MealItem, Unit } from '@/types/nutrition'
import { MAX_GRAMS, clampGrams } from './nutrition'

/** Grams in one unit for this item, or undefined when the unit is not available (grams always are). */
export const unitGrams = (item: Pick<MealItem, 'productId' | 'pieceGrams'>, unit: Unit): number | undefined => {
  if (unit === 'g') return 1
  const product = getProduct(item.productId)
  if (unit === 'piece') return item.pieceGrams ?? product?.pieceGrams
  return product?.spoonGrams
}

export const availableUnits = (item: Pick<MealItem, 'productId' | 'pieceGrams'>): Unit[] =>
  (['g', 'piece', 'spoon'] as const).filter((unit) => unitGrams(item, unit) !== undefined)

/** Allowed counts: halves from 0.5 up to 50. */
export const parseCount = (text: string): number | null => {
  const trimmed = text.trim().replace(',', '.')
  if (!/^\d{1,2}(\.5|\.0)?$/.test(trimmed)) return null
  const value = Number(trimmed)
  return value >= 0.5 && value <= 50 ? value : null
}

export const roundCount = (value: number) => Math.max(0.5, Math.min(50, Math.round(value * 2) / 2))

/** Switch the unit of an item: grams stay the truth, count is derived (rounded to halves). */
export const withUnit = (item: MealItem, unit: Unit): MealItem => {
  const grams = unitGrams(item, unit)
  if (!grams || unit === 'g') return { ...item, unit: undefined, count: undefined }
  const count = roundCount(item.grams / grams)
  return { ...item, unit, count, grams: clampGrams(count * grams), edited: true }
}

/** Set a count in the current unit; grams follow. */
export const withCount = (item: MealItem, count: number): MealItem => {
  const unit = item.unit ?? 'g'
  const grams = unitGrams(item, unit)
  if (!grams || unit === 'g') return { ...item, grams: clampGrams(count), edited: true }
  const safe = roundCount(count)
  return { ...item, count: safe, grams: Math.min(MAX_GRAMS, clampGrams(safe * grams)), edited: true }
}

/** Grams typed directly drop the unit (otherwise count and grams would disagree). */
export const withGrams = (item: MealItem, grams: number): MealItem => ({ ...item, grams: clampGrams(grams), edited: true, unit: undefined, count: undefined })
