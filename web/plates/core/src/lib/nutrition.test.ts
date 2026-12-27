import { describe, expect, it } from 'vitest'
import { nutrientCoverage } from './coreExport'
import { DISHES, PRODUCT_MAP } from '@/data/foods'
import type { MealItem } from '@/types/nutrition'
import { clampGrams, customFoodError, goalsError } from './validation'
import { changeItemWeight, editableItems, totalGrams, weighDish, itemsAtScale, portionScale, weighItems, checkImage, createItem, emptyNutrition, energyShares, formatAmount, formatCalories, hasVisibleGap, itemsFromDish, NUTRIENT_KEYS, rescaleItems, scaleNutrition, sumNutrition } from './nutrition'

describe('dish nutrition reconciliation', () => {
  it.each([
    ['caesar_salad', 442.4],
    ['pizza', 795],
  ])('uses the reference nutrition of %s instead of recipe calories', (dishId, expectedCalories) => {
    const dish = DISHES[dishId]
    const items = itemsFromDish(dish)
    const total = sumNutrition(items)
    expect(total.calories).toBeCloseTo(expectedCalories, 6)
    NUTRIENT_KEYS.forEach((key) => {
      expect(total[key]).toBeCloseTo(dish.nutrition[key] * dish.portion / 100, 6)
    })
  })

  it('keeps the dish total after portion scaling', () => {
    const dish = DISHES.caesar_salad
    expect(sumNutrition(itemsFromDish(dish, 0.7)).calories).toBeCloseTo(442.4 * 0.7, 6)
  })
})

describe('portion changes', () => {
  it('restores entered grams and totals after rounding and clipping at another scale', () => {
    const base = portionScale(1, 27)
    const inputs = [42, 2900].map((grams) => createItem(PRODUCT_MAP.apple, grams, 'custom'))
    const entries = weighItems(inputs, base)
    const weights = (portion: number, size: number) => itemsAtScale(entries, portionScale(portion, size)).map(item => item.grams)
    expect(weights(.7, 27)).toEqual([29, 2030])
    expect(weights(1.35, 27)).toEqual([57, 3000])
    expect(weights(1, 24)).toEqual([37, 2578])
    expect(weights(1, 27)).toEqual([42, 2900])
    expect(sumNutrition(itemsAtScale(entries, base))).toEqual(sumNutrition(inputs))
    entries[1] = { item: { ...inputs[1], grams: 77 }, scale: portionScale(.7, 24) }
    expect(weights(1, 27)).toEqual([42, 124])
    expect(weights(.7, 24)).toEqual([26, 77])
  })

  it('preserves manual edits, additions and item identity', () => {
    const original = itemsFromDish(DISHES.caesar_salad)
    const edited = original.slice(1).map((item, index) => index === 0 ? { ...item, grams: 77 } : item)
    const custom = createItem(PRODUCT_MAP.apple, 123, 'custom')
    const scaled = rescaleItems([...edited, custom], 1.35)
    expect(scaled).toHaveLength(edited.length + 1)
    expect(scaled.some((item) => item.id === original[0].id)).toBe(false)
    expect(scaled[0]).toMatchObject({ id: edited[0].id, grams: 104, name: edited[0].name })
    expect(scaled.at(-1)).toMatchObject({ id: custom.id, grams: 166, source: 'custom' })
  })
})

describe('numeric boundaries', () => {
  it('clamps grams and never propagates NaN', () => {
    expect(clampGrams(1e9)).toBe(3000)
    expect(clampGrams(Number.NaN)).toBe(1)
    expect(scaleNutrition(PRODUCT_MAP.apple.nutrition, Number.NaN).calories).toBe(0)
  })

  it('rejects non-finite and inconsistent goals', () => {
    expect(goalsError({ calories: Number.NaN, proteinPercent: 20, fatPercent: 30, carbsPercent: 50 })).toBeTruthy()
    expect(goalsError({ calories: 2000, proteinPercent: 90, fatPercent: 30, carbsPercent: 50 })).toBeTruthy()
    expect(goalsError({ calories: 2000, proteinPercent: 20, fatPercent: 30, carbsPercent: 50 })).toBeNull()
  })

  it('does not mutate item identities when ratio is unchanged', () => {
    const items: MealItem[] = itemsFromDish(DISHES.sushi)
    expect(rescaleItems(items, 1)).toBe(items)
  })
})

describe('diary inputs', () => {
  it('sums rounded percentages to 100 and keeps an empty diary at zero', () => {
    for (const [protein, fat, carbs] of [[1, 1, 1], [9, 4, 9], [0, 0, 4]]) {
      const shares = energyShares({ ...emptyNutrition(), protein, fat, carbs })
      expect(shares.protein + shares.fat + shares.carbs).toBe(100)
    }
    expect(energyShares(emptyNutrition())).toEqual({ protein: 0, fat: 0, carbs: 0 })
  })

  it('rejects impossible amounts, including overflows and contradictory calories', () => {
    expect(customFoodError({ ...emptyNutrition(), protein: 200 })).toBeTruthy()
    expect(customFoodError({ ...emptyNutrition(), calories: 1e308 })).toBeTruthy()
    expect(customFoodError({ ...emptyNutrition(), calories: 10, fat: 80 })).toBeTruthy()
    expect(customFoodError({ ...emptyNutrition(), calories: 100, protein: 25 })).toBeNull()
  })

  it('refuses oversized and unsupported photos before decoding', () => {
    expect(() => checkImage({ type: 'image/png', size: 12 * 1024 * 1024 + 1 } as File)).toThrow()
    expect(() => checkImage({ type: 'image/svg+xml', size: 120 } as File)).toThrow()
  })

  it('calibrates every dish to reference values at its default portion', () => {
    for (const dish of Object.values(DISHES).filter((entry) => entry.recipe?.length)) {
      const total = sumNutrition(itemsFromDish(dish))
      for (const key of NUTRIENT_KEYS) {
        expect(total[key]).toBeCloseTo(dish.nutrition[key] * dish.portion / 100, 6)
      }
    }
  })
})

describe('nutrition display', () => {
  it('distinguishes confirmed zero, a trace and unavailable values', () => {
    expect(formatAmount(0)).toBe('0')
    expect(formatAmount(0.0004)).toBe('<0,1')
    expect(formatAmount(0.04)).toBe('<0,1')
    expect(formatAmount(0.1)).not.toBe('<0,1')
    expect(formatAmount(Number.NaN)).toBe('—')
    expect(formatCalories(0.01)).toBe('<0,1')
    expect(formatCalories(0)).toBe('0')
    expect(formatCalories(15.7)).toBe('16')
  })

  it('does not warn about a hidden field and keeps an empty plate unknown', () => {
    const item: MealItem = { id: 'one', name: 'Test', grams: 1, source: 'custom', nutrition: emptyNutrition(),
      missingNutrients: ['saturatedFat'] }
    expect(hasVisibleGap(nutrientCoverage([item]))).toBe(false)
    expect(hasVisibleGap(nutrientCoverage([{ ...item, missingNutrients: ['salt'] }]))).toBe(true)
    expect(nutrientCoverage([item]).calories.complete).toBe(true)
    expect(nutrientCoverage([]).calories.complete).toBe(false)
  })
})

describe('whole recipe weights', () => {
  it('conserves the serving and nutrients at every offered portion and diameter', () => {
    const base = portionScale(1, 27)
    for (const dish of Object.values(DISHES).filter(d => d.id !== 'manual_meal')) {
      const original = weighDish(dish, base)
      for (const percent of [70, 100, 135]) {
        for (const diameter of [21, 24, 27, 30]) {
          const scale = portionScale(percent / 100, diameter)
          const target = Math.round(dish.portion * percent * diameter / 2700)
          const items = itemsAtScale(original, scale)
          const direct = weighDish(dish, scale).map(entry => entry.item)
          expect(totalGrams(items)).toBe(target)
          expect(items.map(i => i.id)).toEqual(original.map(entry => entry.item.id))
          expect(items.map(i => i.grams)).toEqual(direct.map(i => i.grams))
          const total = sumNutrition(items)
          for (const key of NUTRIENT_KEYS) expect(total[key]).toBeCloseTo(dish.nutrition[key] * target / 100, 6)
        }
      }
    }
  })

  it('freezes the displayed weights when the user changes a recipe', () => {
    const base = portionScale(1, 27)
    const large = portionScale(1.35, 27)
    const entries = weighDish(DISHES.caesar_salad, base)
    const shown = itemsAtScale(entries, large)
    const edited = editableItems(entries, large).slice(1)
    expect(edited.map(e => e.item)).toEqual(shown.slice(1))
    edited[0] = { item: { ...edited[0].item, grams: 77 }, scale: large }
    expect(editableItems(edited, base)).toBe(edited)
    expect(itemsAtScale(edited, base)[0].grams).toBe(57)
    expect(itemsAtScale(edited, large)).toEqual([edited[0].item, ...shown.slice(2)])
  })
})

it('preserves a scaled item at the limit and accepts fractional grams', () => {
  const normal = portionScale(1, 27)
  const large = portionScale(1.35, 27)
  const entries = weighDish(DISHES.caesar_salad, normal)
  const id = entries[0].item.id
  const heavy = changeItemWeight(entries, normal, id, 2500)
  const grams = (scale: number) => itemsAtScale(heavy, scale)[0].grams
  expect(grams(large)).toBe(3000)
  expect(changeItemWeight(heavy, large, id, 3010)).toBe(heavy)
  expect(grams(normal)).toBe(2500)
  expect(changeItemWeight(entries, normal, id, entries[0].item.grams)).toBe(entries)
  const tiny = changeItemWeight(entries, normal, id, 1.5)
  expect(itemsAtScale(tiny, normal)[0].grams).toBe(1.5)
  expect(createItem(PRODUCT_MAP.apple, 1.5).grams).toBe(1.5)
})
