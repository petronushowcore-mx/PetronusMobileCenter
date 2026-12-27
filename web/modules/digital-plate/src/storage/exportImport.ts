import type { BodyLog, Goals, Meal, MyProduct, Settings } from '@/types/nutrition'
import { bodyLogValue, mergeWaterIntakes, normalizeBodyLog, waterIntakeDay, WaterIntakeConflictError } from './bodyStore'
import { parseEatingJournal, type EatingJournal } from '@/lib/eatingJournal'
import { isPastRetention } from '@/lib/retention'
import { renameDuplicates, upgradeMeal } from './diaryStore'
import { migrateLegacyMeal } from './migrate'
import { normalizeMyProducts } from './myProducts'
import { exportSchema, exportedPhotoSchema, goalsSchema, mealSchema } from './schema'
import { normalizeSettings } from './settingsStore'

/** Without photos a diary is small; with full photos (opt-in) it can grow, so the limit is generous but finite. Bytes, not characters. */
export const MAX_IMPORT_MB = 100
export const MAX_IMPORT_BYTES = MAX_IMPORT_MB * 1024 * 1024

/** Checked on File.size BEFORE the file is read into memory. */
export const isImportTooLarge = (bytes: number) => !Number.isFinite(bytes) || bytes > MAX_IMPORT_BYTES

/** UTF-8 size of a string without allocating a copy. */
export const utf8ByteLength = (text: string): number => {
  let bytes = 0
  for (let index = 0; index < text.length; index += 1) {
    const code = text.charCodeAt(index)
    if (code < 0x80) bytes += 1
    else if (code < 0x800) bytes += 2
    else if (code >= 0xd800 && code <= 0xdbff && index + 1 < text.length) { bytes += 4; index += 1 }
    else bytes += 3
  }
  return bytes
}
export const EXPORT_VERSION = 4
const LEGACY_EXPORT_VERSION = 3
const JOURNAL_EXPORT_VERSION = 5

export type ExportInput = {
  meals: Meal[]
  goals: Goals
  settings?: Settings
  body?: BodyLog
  eatingJournal?: EatingJournal
  myProducts?: MyProduct[]
  /** photoId -> data URL. Only passed when the user ticked "include full photos". */
  photos?: Map<string, string>
}

/** Default export: thumbnails only. Full photos are attached per meal as `photo` only when given. Locale is a device choice and is not exported. */
export const buildExport = (input: ExportInput, now = new Date()) => {
  const { locale: _locale, ...settings } = input.settings ?? ({} as Partial<Settings>)
  void _locale
  const body = input.body ? bodyLogValue(input.body) : undefined
  const journal = input.eatingJournal
  const eatingJournal = journal && (
    journal.signals.length || journal.fasts.length || journal.measurements.length ||
    journal.settingsConfigured || journal.settings.goal !== 'none' || journal.settings.reminders || journal.settings.window
  ) ? journal : undefined
  return JSON.stringify({
    app: 'tarelka',
    version: eatingJournal ? JOURNAL_EXPORT_VERSION : body?.version === 2 ? EXPORT_VERSION : LEGACY_EXPORT_VERSION,
    exportedAt: now.toISOString(),
    includesPhotos: Boolean(input.photos),
    meals: input.meals.map((meal) => {
      const photo = meal.photoId ? input.photos?.get(meal.photoId) : undefined
      return { ...meal, photoId: undefined, ...(photo ? { photo } : {}) }
    }),
    goals: input.goals,
    settings: input.settings ? settings : undefined,
    body,
    eatingJournal,
    myProducts: input.myProducts,
  }, null, 2)
}

export type ImportResult =
  | { ok: true; meals: Meal[]; goals?: Goals; settings?: Partial<Settings>; body?: BodyLog; eatingJournal?: EatingJournal; myProducts?: MyProduct[]; photos: Map<string, string>; skipped: number; renamed: number }
  | { ok: false; error: 'too_large' | 'not_json' | 'wrong_format' | 'empty' }

/** Validates current backups, or a bare v1 array from the original app. */
export const parseImport = (text: string): ImportResult => {
  // A UTF-16 unit is at least one UTF-8 byte, so the cheap length check never lets a too large file through.
  if (text.length > MAX_IMPORT_BYTES || utf8ByteLength(text) > MAX_IMPORT_BYTES) return { ok: false, error: 'too_large' }
  let json: unknown
  try { json = JSON.parse(text) } catch { return { ok: false, error: 'not_json' } }
  let rawMeals: unknown[]
  let goals: Goals | undefined
  let settings: Partial<Settings> | undefined
  let body: BodyLog | undefined
  let eatingJournal: EatingJournal | undefined
  let myProducts: MyProduct[] | undefined
  if (Array.isArray(json)) {
    rawMeals = json
  } else {
    const top = exportSchema.safeParse(json)
    if (!top.success) return { ok: false, error: 'wrong_format' }
    rawMeals = top.data.meals
    const parsedGoals = goalsSchema.safeParse(top.data.goals)
    goals = parsedGoals.success ? parsedGoals.data : undefined
    if (top.data.settings !== undefined) {
      const { locale: _locale, ...rest } = normalizeSettings(top.data.settings).settings
      void _locale
      settings = rest
    }
    if (top.data.body !== undefined) {
      const parsed = normalizeBodyLog(top.data.body)
      if (parsed.unsafeEventData || (top.data.version >= EXPORT_VERSION && parsed.dropped)) return { ok: false, error: 'wrong_format' }
      body = parsed.body
    }
    if (top.data.version === JOURNAL_EXPORT_VERSION || top.data.eatingJournal !== undefined) {
      const journal = parseEatingJournal(top.data.eatingJournal)
      if (top.data.version !== JOURNAL_EXPORT_VERSION || !journal) return { ok: false, error: 'wrong_format' }
      eatingJournal = journal
    }
    if (top.data.myProducts) myProducts = normalizeMyProducts(top.data.myProducts)
  }
  const entries: { meal: Meal; photo?: string }[] = []
  let skipped = 0
  for (const record of rawMeals) {
    const photo = record && typeof record === 'object' ? (record as { photo?: unknown }).photo : undefined
    const v2 = mealSchema.safeParse(record)
    if (v2.success) {
      entries.push({ meal: upgradeMeal({ ...v2.data, photoId: undefined }), photo: photo !== undefined && exportedPhotoSchema.safeParse(photo).success ? photo as string : undefined })
      continue
    }
    const legacy = migrateLegacyMeal(record)
    if (legacy) {
      const { legacyImage: _legacyImage, ...rest } = legacy
      void _legacyImage
      entries.push({ meal: upgradeMeal(rest) })
    } else skipped += 1
  }
  // The same id twice in one file: the later one is kept under a new id (and reported), not silently overwritten.
  const { meals: renamedEntries, renamed } = renameDuplicates(entries.map((entry) => ({ ...entry, id: entry.meal.id })))
  const meals = renamedEntries.map((entry) => ({ ...entry.meal, id: entry.id }))
  const photos = new Map<string, string>()
  for (const entry of renamedEntries) if (entry.photo) photos.set(entry.id, entry.photo)
  const hasBody = body && (Object.keys(body.water).length || Object.keys(body.weight).length || body.waterIntakes?.length)
  if (!meals.length && !goals && !myProducts?.length && !hasBody && !eatingJournal) return { ok: false, error: rawMeals.length ? 'wrong_format' : 'empty' }
  return { ok: true, meals, goals, settings, body, eatingJournal, myProducts, photos, skipped, renamed }
}

/** Imported records replace local ones with the same id; others are added. Pending records without a photo cannot be counted, so they become failed. */
export const mergeMeals = (current: Meal[], incoming: Meal[]): { meals: Meal[]; added: number; replaced: number } => {
  const byId = new Map(current.map((meal) => [meal.id, meal]))
  let added = 0
  let replaced = 0
  for (const meal of incoming) {
    const fixed: Meal = meal.status === 'pending' && !meal.photoId ? { ...meal, status: 'failed', lastError: 'no_photo' } : meal
    if (byId.has(meal.id)) replaced += 1
    else added += 1
    byId.set(meal.id, fixed)
  }
  return { meals: [...byId.values()], added, replaced }
}

/**
 * Full photos from an import are restored only for records still inside the retention period; older ones would be deleted
 * on the next start anyway, so they keep the thumbnail and are marked at once (the user is told how many).
 */
export const photosToRestore = (meals: Meal[], photos: Map<string, string>, retentionDays: number | null, now: Date = new Date()) => {
  const restore = new Map<string, string>()
  let tooOld = 0
  for (const meal of meals) {
    const photo = photos.get(meal.id)
    if (!photo) continue
    if (isPastRetention(meal, retentionDays, now)) tooOld += 1
    else restore.set(meal.id, photo)
  }
  return { restore, tooOld }
}

/** Legacy totals are opaque: combining distinct totals with events for the same day can double-count water. */
export const mergeBody = (current: BodyLog, incoming: BodyLog): BodyLog => {
  const currentEvents = current.waterIntakes ?? []
  const incomingEvents = incoming.waterIntakes ?? []
  for (const entry of currentEvents) {
    const day = waterIntakeDay(entry)
    if (Object.hasOwn(incoming.water, day) && incoming.water[day] !== current.water[day]) throw new WaterIntakeConflictError()
  }
  for (const entry of incomingEvents) {
    const day = waterIntakeDay(entry)
    if (Object.hasOwn(current.water, day) && current.water[day] !== incoming.water[day]) throw new WaterIntakeConflictError()
  }
  const waterIntakes = mergeWaterIntakes(currentEvents, incomingEvents)
  return {
    water: { ...current.water, ...incoming.water },
    weight: { ...current.weight, ...incoming.weight },
    ...(waterIntakes.length ? { waterIntakes } : {}),
  }
}

/** My products merge by id; imported entries win. */
export const mergeMyProducts = (current: MyProduct[], incoming: MyProduct[]): MyProduct[] => {
  const byId = new Map(current.map((product) => [product.id, product]))
  for (const product of incoming) byId.set(product.id, product)
  return [...byId.values()]
}
