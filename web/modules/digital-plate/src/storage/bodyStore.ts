import { z } from 'zod'
import type { BodyLog, WaterIntake } from '@/types/nutrition'
import type { KV } from './kv'
import { bodyLogSchema, dateKeySchema, waterValueSchema, weightValueSchema } from './schema'

const BODY_KEY = 'tarelka-body'

export const emptyBodyLog = (): BodyLog => ({ water: {}, weight: {} })

const utcTimestamp = z.string().regex(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?Z$/).transform((value, ctx) => {
  const ms = Date.parse(value)
  const canonical = Number.isFinite(ms) ? new Date(ms).toISOString() : ''
  if (value === canonical || value === canonical.replace(/\.000Z$/, 'Z')) return canonical
  ctx.addIssue({ code: 'custom', message: 'Invalid UTC intake timestamp' })
  return z.NEVER
})
const waterIntakeSchema = z.strictObject({
  id: z.string().min(1).max(120),
  consumedAt: utcTimestamp,
  utcOffsetMinutes: z.number().int().min(-840).max(840),
  ml: waterValueSchema.min(1),
  revision: z.number().int().min(1),
  deleted: z.literal(true).optional(),
})
const bodyLogV2Schema = bodyLogSchema.extend({ version: z.literal(2), waterIntakes: z.array(z.unknown()) })

export class WaterIntakeConflictError extends Error {
  constructor() {
    super('Conflicting water intake records')
    this.name = 'WaterIntakeConflictError'
  }
}

export const waterIntakeDay = (entry: WaterIntake): string =>
  new Date(Date.parse(entry.consumedAt) + entry.utcOffsetMinutes * 60_000).toISOString().slice(0, 10)

function sameIntake(a: WaterIntake, b: WaterIntake): boolean {
  return a.id === b.id && a.consumedAt === b.consumedAt && a.utcOffsetMinutes === b.utcOffsetMinutes &&
    a.ml === b.ml && a.revision === b.revision && a.deleted === b.deleted
}

function parseIntake(raw: unknown): WaterIntake | undefined {
  const parsed = waterIntakeSchema.safeParse(raw)
  if (parsed.success && dateKeySchema.safeParse(waterIntakeDay(parsed.data)).success) return parsed.data
  return undefined
}

/** Keeps only valid date keys and values: water 0..10000 ml (whole), weight 20..400 kg. */
export const normalizeBodyLog = (value: unknown): { body: BodyLog; dropped: number; unsafeEventData?: true } => {
  const version = value && typeof value === 'object' && 'version' in value ? value.version : undefined
  const parsed = version === 2 ? bodyLogV2Schema.safeParse(value) : bodyLogSchema.safeParse(value)
  if (!parsed.success) return {
    body: emptyBodyLog(),
    dropped: value === undefined || value === null ? 0 : 1,
    ...(typeof version === 'number' && version !== 1 && { unsafeEventData: true as const }),
  }
  const body = emptyBodyLog()
  let dropped = 0
  for (const [date, ml] of Object.entries(parsed.data.water)) {
    if (dateKeySchema.safeParse(date).success && waterValueSchema.safeParse(ml).success) { if ((ml as number) > 0) body.water[date] = ml as number } else dropped += 1
  }
  for (const [date, kg] of Object.entries(parsed.data.weight)) {
    if (dateKeySchema.safeParse(date).success && weightValueSchema.safeParse(kg).success) body.weight[date] = Math.round((kg as number) * 10) / 10
    else dropped += 1
  }
  if (parsed.data.version === 2) {
    const events = new Map<string, WaterIntake>()
    for (const raw of parsed.data.waterIntakes) {
      const entry = parseIntake(raw)
      if (!entry) return { body, dropped: dropped + 1, unsafeEventData: true }
      const previous = events.get(entry.id)
      if (previous && !sameIntake(previous, entry)) return { body, dropped: dropped + 1, unsafeEventData: true }
      if (!previous) events.set(entry.id, entry)
    }
    if (dropped) return { body, dropped, unsafeEventData: true }
    if (events.size) body.waterIntakes = [...events.values()]
  }
  return { body, dropped }
}

export const loadBodyLog = (kv: KV): BodyLog => {
  const raw = kv.getItem(BODY_KEY)
  if (!raw) return emptyBodyLog()
  try { return normalizeBodyLog(JSON.parse(raw)).body } catch { return emptyBodyLog() }
}

export const bodyLogValue = (body: BodyLog) => body.waterIntakes?.length
  ? { version: 2, water: body.water, weight: body.weight, waterIntakes: body.waterIntakes }
  : { version: 1, water: body.water, weight: body.weight }

export const saveBodyLog = (kv: KV, body: BodyLog): boolean => {
  try {
    const serialized = bodyLogValue(body)
    if (serialized.version === 2 && normalizeBodyLog(serialized).unsafeEventData) return false
    const stored = kv.getItem(BODY_KEY)
    let raw: unknown
    try { raw = stored ? JSON.parse(stored) : undefined } catch { return false }
    const previous = normalizeBodyLog(raw)
    if (previous.unsafeEventData) return false
    const next = new Map(body.waterIntakes?.map((entry) => [entry.id, entry]))
    for (const entry of previous.body.waterIntakes ?? []) {
      const replacement = next.get(entry.id)
      if (!replacement || replacement.revision < entry.revision ||
          (replacement.revision === entry.revision && !sameIntake(entry, replacement)) ||
          (entry.deleted && !replacement.deleted)) return false
    }
    kv.setItem(BODY_KEY, JSON.stringify(serialized))
    return true
  } catch { return false }
}

export const WATER_STEP = 250

export const addWater = (body: BodyLog, date: string, delta: number): BodyLog => {
  const next = Math.max(0, Math.min(10000, (body.water[date] ?? 0) + delta))
  const water = { ...body.water }
  if (next > 0) water[date] = next
  else delete water[date]
  return { ...body, water }
}

export const waterIntakesForDay = (body: BodyLog, day: string): WaterIntake[] =>
  (body.waterIntakes ?? []).filter((entry) => !entry.deleted && waterIntakeDay(entry) === day)

export const waterForDay = (body: BodyLog, day: string): number =>
  waterIntakesForDay(body, day).reduce((ml, entry) => ml + entry.ml, body.water[day] ?? 0)

/** Each edit replaces the same event. A repeated write of that revision leaves the state as it was. */
export function saveWaterIntake(body: BodyLog, raw: WaterIntake): BodyLog {
  const entry = parseIntake(raw)
  if (!entry) throw new WaterIntakeConflictError()
  const events = body.waterIntakes ?? []
  const previous = events.find(({ id }) => id === entry.id)
  if (!previous) {
    if (entry.revision !== 1 || entry.deleted) throw new WaterIntakeConflictError()
    return { ...body, waterIntakes: [...events, entry] }
  }
  if (sameIntake(previous, entry)) return body
  if (previous.deleted || entry.revision !== previous.revision + 1 || (entry.deleted &&
      (entry.consumedAt !== previous.consumedAt || entry.utcOffsetMinutes !== previous.utcOffsetMinutes || entry.ml !== previous.ml))) {
    throw new WaterIntakeConflictError()
  }
  return { ...body, waterIntakes: events.map((item) => item.id === entry.id ? entry : item) }
}

/** Full backups carry the latest revision of each id, including removals. */
export function mergeWaterIntakes(current: readonly WaterIntake[], incoming: readonly WaterIntake[]): WaterIntake[] {
  const events = new Map(current.map((entry) => [entry.id, entry]))
  for (const entry of incoming) {
    const previous = events.get(entry.id)
    if (!previous) events.set(entry.id, entry)
    else if (entry.revision === previous.revision && !sameIntake(previous, entry)) throw new WaterIntakeConflictError()
    else if (entry.revision > previous.revision) {
      if (previous.deleted && !entry.deleted) throw new WaterIntakeConflictError()
      events.set(entry.id, entry)
    }
  }
  return [...events.values()]
}

/** Parses typed body weight: 20..400 kg, one decimal, comma or dot. */
export const parseWeightKg = (text: string): number | null => {
  const trimmed = text.trim().replace(',', '.')
  if (!/^\d{2,3}(\.\d)?$/.test(trimmed)) return null
  const value = Number(trimmed)
  return value >= 20 && value <= 400 ? value : null
}

export const setWeight = (body: BodyLog, date: string, kg: number | null): BodyLog => {
  const weight = { ...body.weight }
  if (kg === null) delete weight[date]
  else weight[date] = Math.round(kg * 10) / 10
  return { ...body, weight }
}
