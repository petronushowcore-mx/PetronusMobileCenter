import { z } from 'zod'
import type { KV } from '@/storage/kv'
import type { Meal, MealItem, MealType } from '@/types/nutrition'

export const EATING_JOURNAL_KEY = 'tarelka.eating-journal.v1'

const MAX_ENTRIES = 10_000
const MAX_STORAGE_LENGTH = 4_000_000
const DAY_MS = 24 * 60 * 60 * 1000
const idSchema = z.string().min(1).max(160)
const offsetSchema = z.int().min(-840).max(840)
const utcSchema = z.iso.datetime({ precision: 3 })
const mealTimeSchema = z.iso.datetime({ offset: true }).max(40)
const clockSchema = z.string().regex(/^(?:[01]\d|2[0-3]):[0-5]\d$/)
const signalKindSchema = z.enum(['hunger', 'thirst', 'craving', 'unsure'])
const signalSchema = z.strictObject({
  id: idSchema,
  at: utcSchema,
  utcOffsetMinutes: offsetSchema,
  kind: signalKindSchema,
  mealId: idSchema.optional(),
}).refine((signal) => signal.mealId === undefined || signal.kind === 'hunger')
const fastSchema = z.strictObject({
  id: idSchema,
  startedAt: utcSchema,
  startUtcOffsetMinutes: offsetSchema,
  endedAt: utcSchema.optional(),
  endUtcOffsetMinutes: offsetSchema.optional(),
}).refine((fast) => (fast.endedAt === undefined) === (fast.endUtcOffsetMinutes === undefined))
const settingsSchema = z.strictObject({
  window: z.strictObject({ start: clockSchema, end: clockSchema }).optional(),
  goal: z.enum(['none', 'wellbeing', 'weight']),
  reminders: z.boolean(),
}).refine(({ window, goal, reminders }) => (!window || window.start !== window.end) && (goal !== 'none' || !reminders))
const measurementValues = {
  weightKg: z.number().positive().max(1500).optional(),
  waistCm: z.number().positive().max(1000).optional(),
  bodyFatPercent: z.number().min(0).max(100).optional(),
  heightCm: z.number().positive().max(300).optional(),
}
const measurementSchema = z.strictObject({
  id: idSchema,
  at: utcSchema,
  utcOffsetMinutes: offsetSchema,
  ...measurementValues,
}).refine(({ weightKg, waistCm, bodyFatPercent, heightCm }) =>
  weightKg !== undefined || waistCm !== undefined || bodyFatPercent !== undefined || heightCm !== undefined,
)
const journalSchema = z.strictObject({
  version: z.literal(1),
  revision: z.int().nonnegative().default(0),
  settingsConfigured: z.boolean().optional(),
  signals: z.array(signalSchema).max(MAX_ENTRIES),
  fasts: z.array(fastSchema).max(MAX_ENTRIES),
  settings: settingsSchema,
  measurements: z.array(measurementSchema).max(MAX_ENTRIES),
})

export type EatingSignalKind = z.infer<typeof signalKindSchema>
export type EatingSettings = z.infer<typeof settingsSchema>
export type FastEntry = z.infer<typeof fastSchema>
export type EatingMeasurement = z.infer<typeof measurementSchema>
export type MeasurementValues = Omit<EatingMeasurement, 'id' | 'at' | 'utcOffsetMinutes'>
export type EatingJournal = z.infer<typeof journalSchema> & { settingsConfigured: boolean }
export type HungerSummary = {
  mealType: MealType
  dishName: string
  dishCode?: string
  count: number
  medianMinutes: number
  latestMealId: string
}

const defaultSettings = (): EatingSettings => ({ goal: 'none', reminders: false })
const equal = (left: unknown, right: unknown) => JSON.stringify(left) === JSON.stringify(right)
const unique = (keys: string[]) => new Set(keys).size === keys.length

export const emptyEatingJournal = (): EatingJournal => ({
  version: 1,
  revision: 0,
  settingsConfigured: false,
  signals: [],
  fasts: [],
  settings: defaultSettings(),
  measurements: [],
})

export const parseEatingJournal = (value: unknown): EatingJournal | null => {
  const parsed = journalSchema.safeParse(value)
  if (!parsed.success) return null
  const data = parsed.data
  const linkedMeals = data.signals.flatMap((signal) => signal.mealId === undefined ? [] : [signal.mealId])
  if (!unique(data.signals.map(({ id }) => id)) || !unique(linkedMeals)
    || !unique(data.measurements.map(({ id }) => id)) || !unique(data.fasts.map(({ id }) => id))
    || data.fasts.filter(({ endedAt }) => endedAt === undefined).length > 1) return null
  const { settingsConfigured, ...stored } = data
  const settingsDiffer = !equal(stored.settings, defaultSettings())
  if (settingsConfigured === false && settingsDiffer) return null
  return { ...stored, settingsConfigured: settingsConfigured ?? settingsDiffer }
}

const readJournal = (raw: string | null): EatingJournal | null => {
  if (raw === null) return emptyEatingJournal()
  if (raw.length > MAX_STORAGE_LENGTH) return null
  return parseEatingJournal(JSON.parse(raw))
}

export const loadEatingJournal = (kv: KV): EatingJournal => {
  try {
    return readJournal(kv.getItem(EATING_JOURNAL_KEY)) ?? emptyEatingJournal()
  } catch {
    return emptyEatingJournal()
  }
}

const mergeRows = <T extends { id: string }>(
  current: T[], incoming: T[], resolve: (left: T, right: T) => T | null,
): T[] | null => {
  const rows = new Map(current.map((row) => [row.id, row]))
  for (const row of incoming) {
    const previous = rows.get(row.id)
    const merged = previous === undefined ? row : resolve(previous, row)
    if (merged === null) return null
    rows.set(row.id, merged)
  }
  return [...rows.values()]
}

const mergeIdentical = <T,>(left: T, right: T) => equal(left, right) ? left : null
const mergeFasts = (left: FastEntry, right: FastEntry) => {
  if (left.startedAt !== right.startedAt || left.startUtcOffsetMinutes !== right.startUtcOffsetMinutes) return null
  if (left.endedAt === undefined) return right
  if (right.endedAt === undefined) return left
  return mergeIdentical(left, right)
}

export const mergeEatingJournal = (current: EatingJournal, incoming: EatingJournal): EatingJournal | null => {
  const left = parseEatingJournal(current)
  const right = parseEatingJournal(incoming)
  if (left === null || right === null) return null

  const signals = mergeRows(left.signals, right.signals, mergeIdentical)
  const fasts = mergeRows(left.fasts, right.fasts, mergeFasts)
  const measurements = mergeRows(left.measurements, right.measurements, mergeIdentical)
  if (signals === null || fasts === null || measurements === null) return null
  const merged = {
    ...left, signals, fasts, measurements,
    settings: left.settingsConfigured ? left.settings : right.settings,
    settingsConfigured: left.settingsConfigured || right.settingsConfigured,
  }
  if (equal(left, merged)) return current
  const next = { ...merged, revision: left.revision + 1 }
  return JSON.stringify(next).length <= MAX_STORAGE_LENGTH ? parseEatingJournal(next) : null
}

export const saveEatingJournal = (kv: KV, journal: EatingJournal): boolean => {
  try {
    const current = readJournal(kv.getItem(EATING_JOURNAL_KEY))
    const next = parseEatingJournal(journal)
    if (current === null || next === null) return false
    if (equal(current, next)) return true
    if (next.revision !== current.revision + 1 || (current.settingsConfigured && !next.settingsConfigured)) return false
    const merged = mergeEatingJournal(current, next)
    if (!merged || !equal(merged.signals, next.signals) || !equal(merged.fasts, next.fasts)
      || !equal(merged.measurements, next.measurements)) return false
    const serialized = JSON.stringify(next)
    if (serialized.length > MAX_STORAGE_LENGTH) return false
    kv.setItem(EATING_JOURNAL_KEY, serialized)
    return true
  } catch {
    return false
  }
}

const timestamp = (date: Date) => {
  if (!Number.isFinite(date.getTime())) return null
  const at = date.toISOString()
  const utcOffsetMinutes = -date.getTimezoneOffset()
  return utcSchema.safeParse(at).success && offsetSchema.safeParse(utcOffsetMinutes).success
    ? { at, utcOffsetMinutes: utcOffsetMinutes || 0 }
    : null
}
const entryId = (kind: string, at: Date, revision: number) => `${kind}-${at.getTime().toString(36)}-${revision.toString(36)}`

const confirmedMealTimes = (meal: Meal) => {
  if (meal.status !== 'done') return null
  const consumed = mealTimeSchema.safeParse(meal.consumedAt)
  const confirmed = mealTimeSchema.safeParse(meal.ownerConfirmedAt)
  if (!consumed.success || !confirmed.success) return null
  const consumedAt = Date.parse(consumed.data)
  const confirmedAt = Date.parse(confirmed.data)
  return Number.isFinite(consumedAt) && Number.isFinite(confirmedAt) ? { consumedAt, confirmedAt } : null
}

export const recordSignal = (journal: EatingJournal, meals: readonly Meal[], kind: EatingSignalKind, at: Date): EatingJournal => {
  const time = timestamp(at)
  if (!time || journal.signals.length >= MAX_ENTRIES || !signalKindSchema.safeParse(kind).success) return journal
  let mealId: string | undefined
  if (kind === 'hunger') {
    const signalTime = at.getTime()
    let latestTime = -Infinity
    for (const meal of meals) {
      const mealTime = confirmedMealTimes(meal)
      if (mealTime === null || mealTime.consumedAt >= signalTime || mealTime.confirmedAt > signalTime
        || mealTime.consumedAt < latestTime) continue
      // Two meals with the same recorded time do not select a unique earlier meal.
      mealId = mealTime.consumedAt === latestTime && mealId !== meal.id ? undefined : meal.id
      latestTime = mealTime.consumedAt
    }
    if (mealId !== undefined && journal.signals.some((signal) => signal.mealId === mealId)) return journal
  }
  const revision = journal.revision + 1
  const signal = signalSchema.safeParse({ id: entryId('signal', at, revision), ...time, kind, ...(mealId === undefined ? {} : { mealId }) })
  return signal.success ? { ...journal, revision, signals: [...journal.signals, signal.data] } : journal
}

const normalizedName = (name: string | undefined) => name?.normalize('NFKC').trim().toLowerCase().replace(/\s+/g, ' ') ?? ''
const ingredientKey = (item: MealItem) => {
  if (item.productId) return `product:${item.productId}`
  if (item.dishCode) return `dish:${item.dishCode}`
  if (item.myProductId) return `mine:${item.myProductId}`
  if (item.barcode) return `barcode:${item.barcode}`
  const label = normalizedName(item.label)
  return label ? `label:${label}` : ''
}

type EatingSignal = EatingJournal['signals'][number]

const hungerObservation = (signal: EatingSignal, meal?: Meal) => {
  if (signal.kind !== 'hunger' || !meal || meal.id !== signal.mealId || !utcSchema.safeParse(signal.at).success) return null
  const signalTime = Date.parse(signal.at)
  const mealTime = confirmedMealTimes(meal)
  // A later confirmation of the edited meal does not unlink an existing observation.
  if (mealTime === null || mealTime.consumedAt > signalTime) return null
  return { meal, mealTime: mealTime.consumedAt, signalTime, minutes: (signalTime - mealTime.consumedAt) / 60_000 }
}

export const hungerMinutesForSignal = (signal: EatingSignal, meals: readonly Meal[]): number | null =>
  hungerObservation(signal, meals.find((meal) => meal.id === signal.mealId))?.minutes ?? null

export const summarizeHunger = (journal: EatingJournal, meals: readonly Meal[], now: Date): HungerSummary[] => {
  const end = now.getTime()
  if (!Number.isFinite(end)) return []
  const start = end - 7 * DAY_MS
  const mealsById = new Map(meals.map((meal) => [meal.id, meal]))
  const groups = new Map<string, { meal: Meal, dishCode?: string, minutes: number[], latestTime: number }>()

  for (const signal of journal.signals) {
    if (signal.kind !== 'hunger' || signal.mealId === undefined) continue
    const observation = hungerObservation(signal, mealsById.get(signal.mealId))
    if (!observation || observation.signalTime < start || observation.signalTime > end || observation.mealTime < start) continue
    const { meal, mealTime, minutes } = observation

    const dishCode = meal.dishCode === 'manual_meal' || meal.dishCode === 'provider' ? undefined : meal.dishCode
    const label = normalizedName(meal.dishLabel)
    const ingredients = meal.items.map(ingredientKey)
    if (ingredients.includes('') || (!dishCode && !label && !ingredients.length)) continue
    const key = JSON.stringify([meal.type, dishCode ?? null, label, [...new Set(ingredients)].sort()])
    const group = groups.get(key) ?? { meal, dishCode, minutes: [], latestTime: mealTime }
    group.minutes.push(minutes)
    if (mealTime > group.latestTime) { group.meal = meal; group.latestTime = mealTime }
    groups.set(key, group)
  }

  return [...groups.values()].filter(({ minutes }) => minutes.length >= 2)
    .sort((left, right) => right.latestTime - left.latestTime)
    .map(({ meal, dishCode, minutes }) => {
      minutes.sort((left, right) => left - right)
      const middle = Math.floor(minutes.length / 2)
      return {
        mealType: meal.type,
        dishName: meal.dishLabel?.trim() || dishCode || meal.items
          .map((item) => item.label ?? item.productId ?? item.dishCode ?? item.barcode ?? item.myProductId)
          .filter(Boolean).join(', '),
        ...(dishCode ? { dishCode } : {}),
        count: minutes.length,
        medianMinutes: minutes.length % 2 ? minutes[middle] : (minutes[middle - 1] + minutes[middle]) / 2,
        latestMealId: meal.id,
      }
    })
}

export const setEatingSettings = (journal: EatingJournal, settings: EatingSettings): EatingJournal => {
  const parsed = settingsSchema.safeParse(settings)
  if (!parsed.success || (journal.settingsConfigured && equal(journal.settings, parsed.data))) return journal
  return { ...journal, revision: journal.revision + 1, settingsConfigured: true, settings: parsed.data }
}

export const startFast = (journal: EatingJournal, at: Date): EatingJournal => {
  const time = timestamp(at)
  if (!time || journal.fasts.length >= MAX_ENTRIES || journal.fasts.some((fast) => fast.endedAt === undefined)) return journal
  const revision = journal.revision + 1
  const fast = { id: entryId('fast', at, revision), startedAt: time.at, startUtcOffsetMinutes: time.utcOffsetMinutes }
  return { ...journal, revision, fasts: [...journal.fasts, fast] }
}

export const stopFast = (journal: EatingJournal, at: Date): EatingJournal => {
  const time = timestamp(at)
  const active = journal.fasts.find((fast) => fast.endedAt === undefined)
  if (!time || !active) return journal
  const ended = { ...active, endedAt: time.at, endUtcOffsetMinutes: time.utcOffsetMinutes }
  return { ...journal, revision: journal.revision + 1, fasts: journal.fasts.map((fast) => fast === active ? ended : fast) }
}

export const recordMeasurement = (journal: EatingJournal, values: MeasurementValues, at: Date): EatingJournal => {
  const time = timestamp(at)
  if (!time || journal.measurements.length >= MAX_ENTRIES) return journal
  const revision = journal.revision + 1
  const measurement = measurementSchema.safeParse({ ...values, id: entryId('measurement', at, revision), ...time })
  return measurement.success ? { ...journal, revision, measurements: [...journal.measurements, measurement.data] } : journal
}
