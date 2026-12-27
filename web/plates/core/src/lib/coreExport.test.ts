import { describe, expect, it } from 'vitest'
import { DEFAULT_GOALS } from '@/data/foods'
import type { Meal } from '@/types/nutrition'
import { createCoreJsonl, createCoreRecords } from './coreExport'

const meal: Meal = {
  id: 'meal-private-id',
  date: '2026-01-15',
  createdAt: '2026-01-15T09:00:00.000Z',
  type: 'Lunch',
  name: 'Private meal name',
  photoId: 'photo-private-id',
  image: 'data:image/png;base64,SECRET_IMAGE',
  items: [{
    id: 'item-1',
    name: 'Food',
    grams: 250,
    nutrition: { calories: 200, protein: 10, fat: 8, carbs: 25, fiber: 4, sugar: 5, saturatedFat: 2, salt: 0.4 },
    source: 'custom',
  }],
}

describe('core JSONL export', () => {
  it('exports totals, goals and deviations with stable ids', () => {
    const first = createCoreJsonl([meal], DEFAULT_GOALS)
    const second = createCoreJsonl([meal], DEFAULT_GOALS)
    expect(first).toBe(second)
    const lines = first.trim().split('\n').map((line) => JSON.parse(line) as Record<string, unknown>)
    expect(lines).toHaveLength(17)
    expect(new Set(lines.map((line) => `${line.kind}:${line.external_id}`)).size).toBe(lines.length)
    expect(lines.every((line) => line.schema_version === '1.0' && line.source === 'tarelka' && line.domain === 'nutrition')).toBe(true)
    expect(lines.every((line) => /(?:Z|[+-]\d{2}:\d{2})$/.test(String(line.occurred_at)))).toBe(true)
    const calories = lines.find((line) => line.external_id === '2026-01-15:total:calories')
    const deviation = lines.find((line) => line.external_id === '2026-01-15:deviation:calories')
    expect(calories?.value).toBe(500)
    expect(deviation?.value).toBe(-1500)
  })

  it('contains no photos, OCR text, image keys or meal names', () => {
    const mealWithOcr = { ...meal, ocrText: 'OCR_SECRET_TEXT' } as Meal & { ocrText: string }
    const output = createCoreJsonl([mealWithOcr], DEFAULT_GOALS)
    expect(output).not.toContain('SECRET_IMAGE')
    expect(output).not.toContain('OCR_SECRET_TEXT')
    expect(output).not.toContain('photo-private-id')
    expect(output).not.toContain('Private meal name')
    expect(output).not.toContain('"image"')
    expect(output).not.toContain('"photoId"')
  })

  it('returns a valid empty export for an empty diary', () => {
    expect(createCoreJsonl([], DEFAULT_GOALS)).toBe('')
    expect(createCoreRecords([], DEFAULT_GOALS)).toEqual([])
  })
})

describe('calendar and provenance', () => {
  it('uses the same UTC offset bounds as the SQL reader and keeps day precision', () => {
    for (const [offset, suffix] of [[-720, '-12:00'], [840, '+14:00']] as const) {
      const rows = createCoreRecords([{ ...meal, dayOffsetMinutes: offset }], DEFAULT_GOALS)
      expect(rows.length).toBeGreaterThan(0)
      for (const row of rows) {
        expect(row.occurred_at).toBe('2026-01-15T00:00:00' + suffix)
        expect(row.payload.time_precision).toBe('day')
        expect(row.payload.day_offset_known).toBe(true)
      }
    }
    for (const offset of [-780, -721, 841, 0.5]) {
      expect(() => createCoreRecords([{ ...meal, dayOffsetMinutes: offset }], DEFAULT_GOALS))
        .toThrow('Invalid local day offset')
    }
  })

  it('uses the captured local day, independent of the exporting machine', () => {
    const source = { ...meal, dayOffsetMinutes: 345 }
    const records = createCoreRecords([source], DEFAULT_GOALS)
    expect(records.every((record) => record.occurred_at === '2026-01-15T00:00:00+05:45')).toBe(true)
    expect(records.every((record) => !record.tags && !record.payload.synthetic)).toBe(true)
    expect(createCoreRecords([{ ...meal, dayOffsetMinutes: -210 }], DEFAULT_GOALS)[0].occurred_at)
      .toBe('2026-01-15T00:00:00-03:30')
  })

  it('preserves unknown offsets on old meals and labels every demo record', () => {
    const records = createCoreRecords([meal], DEFAULT_GOALS, { synthetic: true })
    expect(records[0].occurred_at).toBe('2026-01-15T00:00:00+00:00')
    expect(records.every(({ payload, tags }) => payload.day_offset_known === false
      && payload.synthetic === true && tags?.includes('synthetic'))).toBe(true)
  })

  it('rejects invalid goals, dates and nutrition instead of exporting zeros', () => {
    expect(() => createCoreJsonl([meal], { ...DEFAULT_GOALS, calories: NaN })).toThrow()
    expect(() => createCoreJsonl([meal], { ...DEFAULT_GOALS, fatPercent: 0 })).toThrow()
    expect(() => createCoreJsonl([{ ...meal, date: '2026-02-31' }], DEFAULT_GOALS)).toThrow()
    expect(() => createCoreJsonl([meal, meal], DEFAULT_GOALS)).toThrow()
    const item = { ...meal.items[0], grams: Infinity }
    expect(() => createCoreJsonl([{ ...meal, items: [item] }], DEFAULT_GOALS)).toThrow()
  })
})

it('keeps the metric ID and replaces a partial nutrient with a count', () => {
  const item = { ...meal.items[0], nutrition: { ...meal.items[0].nutrition, protein: 0, salt: 0 } }
  const rows = (items: Meal['items']) => createCoreRecords([{ ...meal, dayOffsetMinutes: 345, items }], DEFAULT_GOALS, { synthetic: true })
  const gap: Meal['items'][number] = { ...item, missingNutrients: ['protein'] }
  const total = (items: Meal['items']) => rows(items).find(row => row.external_id.endsWith(':total:protein'))
  expect(total([item])).toMatchObject({ type: 'nutrition_coverage', payload: { coverage: { unverified_items: 1 } } })
  expect(total([gap])).toMatchObject({ type: 'nutrition_coverage', value: 0, unit: 'items', payload: { coverage: { missing_items: 1 } } })
  expect(total([{ ...item, missingNutrients: [] }])).toMatchObject({ type: 'nutrition_total', value: 0, unit: 'g' })
  const mixed = rows([gap, meal.items[0]])
  expect(mixed).toHaveLength(17)
  expect(mixed[0]).toMatchObject({ occurred_at: '2026-01-15T00:00:00+05:45',
    payload: { synthetic: true, deviations: { protein: null }, nutrition: { protein: null, calories: 1000 } } })
  expect(mixed.find(row => row.external_id.endsWith(':deviation:protein')))
    .toMatchObject({ type: 'nutrition_coverage', value: 1, unit: 'items', payload: { scope: 'deviation' } })
  expect(mixed.find(row => row.external_id.endsWith(':goal:protein'))?.type).toBe('nutrition_goal')
  expect(rows([gap]).find(row => row.external_id.endsWith(':total:salt'))).toMatchObject({ type: 'nutrition_total', value: 0 })
  expect(total([])).toMatchObject({ payload: { coverage: { empty_meals: 1 } } })
  expect(() => rows([{ ...gap, missingNutrients: ['fat'] }])).toThrow()
  expect(() => rows([{ ...gap, missingNutrients: ['protein', 'protein'] }])).toThrow()
})
