import { z } from 'zod'
import { DEFAULT_GOALS } from '@/data/foods'
import { isCalendarDay } from '@/lib/coreExport'
import { goalsError, LIMITS } from '@/lib/validation'
import type { StoredState } from '@/types/nutrition'

export const STATE_KEY = 'tarelka-state-v2'
export const LEGACY_MEALS_KEY = 'tarelka-meals'
export const LEGACY_GOALS_KEY = 'tarelka-goals'

const RESET_KEY = 'tarelka-reset-pending-v1'

const finite = () => z.number().finite()
const nutritionSchema = z.strictObject({
  calories: finite().min(0).max(2000),
  protein: finite().min(0).max(LIMITS.maxNutrientPer100),
  fat: finite().min(0).max(LIMITS.maxNutrientPer100),
  carbs: finite().min(0).max(LIMITS.maxNutrientPer100),
  fiber: finite().min(0).max(LIMITS.maxNutrientPer100),
  sugar: finite().min(0).max(LIMITS.maxNutrientPer100),
  saturatedFat: finite().min(0).max(LIMITS.maxNutrientPer100),
  salt: finite().min(0).max(LIMITS.maxNutrientPer100),
})

const itemSchema = z.strictObject({
  id: z.string().min(1).max(200),
  productId: z.string().min(1).max(200).optional(),
  name: z.string().min(1).max(LIMITS.maxFoodNameLength),
  grams: finite().min(LIMITS.minGrams).max(LIMITS.maxGrams),
  nutrition: nutritionSchema,
  missingNutrients: z.array(z.enum([
    'protein', 'fat', 'carbs', 'fiber', 'sugar', 'saturatedFat', 'salt',
  ])).max(7).optional(),
  source: z.enum(['recipe', 'manual', 'custom']),
}).refine(({ source, missingNutrients, nutrition }) =>
  missingNutrients === undefined || (source === 'custom'
    && missingNutrients.length === new Set(missingNutrients).size
    && missingNutrients.every((key) => nutrition[key] === 0)),
)

const mealSchema = z.strictObject({
  id: z.string().min(1).max(200),
  date: z.string().refine(isCalendarDay),
  dayOffsetMinutes: z.number().int().min(-720).max(840).optional(),
  createdAt: z.string().refine((value) => Number.isFinite(Date.parse(value)), 'Invalid date'),
  type: z.enum(['Breakfast', 'Lunch', 'Dinner', 'Snack']),
  name: z.string().min(1).max(200),
  items: z.array(itemSchema).max(500),
  photoId: z.string().min(1).max(240).optional(),
  image: z.string().startsWith('data:image/').optional(),
  confidence: finite().min(0).max(1).optional(),
})

const goalsSchema = z.strictObject({
  calories: finite().min(LIMITS.minCalories).max(LIMITS.maxCalories),
  proteinPercent: finite().min(0).max(100),
  fatPercent: finite().min(0).max(100),
  carbsPercent: finite().min(0).max(100),
}).refine((goals) => goalsError(goals) === null)

const stateSchema = z.strictObject({
  schemaVersion: z.literal(2),
  meals: z.array(mealSchema).max(10000).refine(
    (meals) => new Set(meals.map((meal) => meal.id)).size === meals.length,
    'Duplicate meal ID.',
  ),
  goals: goalsSchema,
})

export const emptyStoredState = (): StoredState => ({
  schemaVersion: 2,
  meals: [],
  goals: { ...DEFAULT_GOALS },
})

export type StorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>
export type StorageLoad = {
  status: 'empty' | 'ok' | 'corrupted' | 'unavailable'
  state: StoredState
  migrated: boolean
  message?: string
  rawBackup?: string
  revision?: string | null
}

const parseJson = (raw: string | null) => raw === null ? null : JSON.parse(raw) as unknown

const readDiaryKeys = (storage: Pick<StorageLike, 'getItem'>) => ({
  current: storage.getItem(STATE_KEY),
  meals: storage.getItem(LEGACY_MEALS_KEY),
  goals: storage.getItem(LEGACY_GOALS_KEY),
})

export const readStoredState = (storage?: Pick<StorageLike, 'getItem'>): StorageLoad => {
  let raw: Record<string, string | null>
  try {
    const source = storage ?? window.localStorage
    raw = readDiaryKeys(source)
    if (source.getItem(RESET_KEY) !== null) {
      return {
        status: 'corrupted', state: emptyStoredState(), migrated: false, rawBackup: JSON.stringify(raw),
        message: 'Reset incomplete. Save the available copy. Confirm the reset again to finish deleting your data.',
      }
    }
  } catch {
    return {
      status: 'unavailable',
      state: emptyStoredState(),
      migrated: false,
      message: 'The browser blocked access to local storage.',
    }
  }

  const rawBackup = JSON.stringify(raw)
  const corrupted = (message: string): StorageLoad => ({
    status: 'corrupted', state: emptyStoredState(), migrated: false, message, rawBackup,
  })

  try {
    if (raw.current !== null) {
      const parsed = stateSchema.safeParse(parseJson(raw.current))
      if (!parsed.success) return corrupted('Unknown storage version or invalid data format.')
      const migrated = parsed.data.meals.some((meal) => Boolean(meal.image))
      return {
        status: 'ok',
        state: parsed.data,
        revision: raw.current,
        migrated,
        rawBackup: migrated ? rawBackup : undefined,
      }
    }

    if (raw.meals === null && raw.goals === null) {
      return { status: 'empty', state: emptyStoredState(), migrated: false, revision: null }
    }

    const meals = raw.meals === null ? [] : parseJson(raw.meals)
    const goals = raw.goals === null ? DEFAULT_GOALS : parseJson(raw.goals)
    const parsed = stateSchema.safeParse({ schemaVersion: 2, meals, goals })
    if (!parsed.success) return corrupted('Old diary entries or targets are corrupt.')
    return {
      status: 'ok',
      state: parsed.data,
      migrated: true,
      revision: null,
      rawBackup,
    }
  } catch {
    return corrupted('Could not read JSON from local storage.')
  }
}

export const withDiaryLock = async <T>(action: () => T | Promise<T>): Promise<T> => {
  if (typeof navigator !== 'undefined' && navigator.locks) {
    return navigator.locks.request(STATE_KEY, action)
  }
  return action()
}

export class DiaryConflict extends Error {
  constructor() {
    super('Your diary changed in another tab. Refresh the page before saving.')
  }
}

export const writeStoredState = (storage: StorageLike, state: StoredState, expected?: string | null) => {
  if (storage.getItem(RESET_KEY) !== null) throw new DiaryConflict()
  const serialized = JSON.stringify(stateSchema.parse(state))
  if (expected !== undefined && storage.getItem(STATE_KEY) !== expected) throw new DiaryConflict()
  storage.setItem(STATE_KEY, serialized)
  // After setItem succeeds the v2 snapshot is authoritative even if cleanup is denied.
  try {
    storage.removeItem(LEGACY_MEALS_KEY)
    storage.removeItem(LEGACY_GOALS_KEY)
  } catch {
    return serialized
  }
  return serialized
}

const checkBackup = (storage: Pick<StorageLike, 'getItem'>, expectedBackup: string | undefined) => {
  // Recovery may have stayed open while another tab repaired a legacy or v2 diary.
  if (!expectedBackup || JSON.stringify(readDiaryKeys(storage)) !== expectedBackup) throw new DiaryConflict()
}

export const clearStoredState = (storage: Pick<StorageLike, 'getItem' | 'removeItem'>, expectedBackup: string | undefined) => {
  checkBackup(storage, expectedBackup)
  storage.removeItem(STATE_KEY)
  storage.removeItem(LEGACY_MEALS_KEY)
  storage.removeItem(LEGACY_GOALS_KEY)
}

// Called only on explicit confirmation, inside withDiaryLock. An interrupted
// reset stays visible, even if the last text key was already removed.
export const resetDiary = async (
  storage: StorageLike, expectedBackup: string | undefined, clearMedia: () => Promise<void>,
) => {
  checkBackup(storage, expectedBackup)
  storage.setItem(RESET_KEY, '1')
  await clearMedia()
  clearStoredState(storage, expectedBackup)
  storage.removeItem(RESET_KEY)
}
