import type { Goals, Meal, MealItem, Nutrition } from '@/types/nutrition'

export type NutrientCoverage = Record<keyof Nutrition, {
  known_items: number
  missing_items: number
  unverified_items: number
  empty_meals: number
  complete: boolean
}>

export const nutrientCoverage: (items: MealItem[], emptyMeals?: number) => NutrientCoverage

export type CoreMetric = {
  schema_version: '1.0'
  kind: 'metric'
  source: 'tarelka'
  external_id: string
  domain: 'nutrition'
  type: string
  title: string
  occurred_at: string
  tags?: string[]
  value: number
  unit: string
  payload: Record<string, unknown>
}

export type CoreObservation = {
  schema_version: '1.0'
  kind: 'observation'
  source: 'tarelka'
  external_id: string
  domain: 'nutrition'
  type: 'nutrition_day'
  title: string
  occurred_at: string
  tags?: string[]
  summary: string
  payload: {
    date: string
    time_precision: 'day'
    day_offset_known: boolean
    synthetic?: boolean
    meal_count: number
    coverage: NutrientCoverage
    nutrition: Record<keyof Nutrition, number | null>
    goals: { calories: number; protein: number; fat: number; carbs: number }
    deviations: Record<'calories' | 'protein' | 'fat' | 'carbs', number | null>
  }
}

export const isCalendarDay: (date: unknown) => boolean
export const createCoreRecords: (meals: Meal[], goals: Goals, options?: { synthetic?: boolean }) => Array<CoreMetric | CoreObservation>
export const createCoreJsonl: (meals: Meal[], goals: Goals, options?: { synthetic?: boolean }) => string
