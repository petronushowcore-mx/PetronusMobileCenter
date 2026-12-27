import { z } from 'zod'
import { DEFAULT_GOALS } from '@/data/foods'
import { newId } from '@/lib/nutrition'
import { nutritionSourceOf } from '@/lib/source'
import type { Goals, Locale, Meal } from '@/types/nutrition'
import { STORE_KV, STORE_PHOTOS, hasIndexedDb, idbRequest, openTarelkaDb } from './idb'
import type { KV } from './kv'
import { migrateLegacyMeal, type MigratedMeal } from './migrate'
import { goalsSchema, mealSchema } from './schema'
import { loadSettings, saveSettings } from './settingsStore'

/** Diary format: v2/v3 lived in localStorage; v4 lives in IndexedDB with a revision for safe writes from several tabs. */
export const DIARY_VERSION = 4

export const KEYS = {
  /** Old place of the diary (localStorage, v2/v3). Read once, moved to IndexedDB, then removed. */
  diary: 'tarelka-diary-v2',
  legacyMeals: 'tarelka-meals',
  goals: 'tarelka-goals',
  settings: 'tarelka-settings',
  body: 'tarelka-body',
  myProducts: 'tarelka-my-products',
  corruptPrefix: 'tarelka-corrupt-',
} as const

/** Key of the diary inside the IndexedDB "kv" store. */
export const DIARY_DB_KEY = 'diary'

export type LoadNotice = {
  kind: 'diary_corrupt' | 'records_dropped' | 'goals_reset' | 'migrated' | 'diary_newer' | 'duplicates_renamed' | 'backup_failed' | 'storage_high'
  count?: number
  backupKey?: string
}

export type ParsedDiary = {
  meals: MigratedMeal[]
  notices: LoadNotice[]
  rev?: string
  /** Version written by a newer Tarelka: shown, never written over. */
  readOnly: boolean
  corrupt: boolean
  /** Records changed while reading (new fields, renamed duplicates): write them back once. */
  upgraded: boolean
  /** Raw data to copy aside before anything else is written. */
  backups: { key: string; value: unknown }[]
}

export type LoadedDiary = ParsedDiary & { legacyPending: boolean; backend: DiaryBackend }

const topSchema = z.object({ version: z.number().int(), rev: z.string().max(80).optional(), meals: z.array(z.unknown()) })

/** v3 adds nutritionSource to every record (computed from the item sources). Idempotent. */
export const upgradeMeal = <T extends Meal>(meal: T): T => (meal.nutritionSource ? meal : { ...meal, nutritionSource: nutritionSourceOf(meal.items) })

/** Same id twice: the later record gets a new id (and both are kept), never silently dropped. */
export const renameDuplicates = <T extends { id: string }>(meals: T[], makeId: () => string = () => newId('meal')): { meals: T[]; renamed: number } => {
  const seen = new Set<string>()
  const taken = new Set(meals.map((meal) => meal.id))
  let renamed = 0
  const result = meals.map((meal) => {
    if (!seen.has(meal.id)) { seen.add(meal.id); return meal }
    let id = makeId()
    while (taken.has(id)) id = makeId()
    taken.add(id)
    seen.add(id)
    renamed += 1
    return { ...meal, id }
  })
  return { meals: result, renamed }
}

const safeJson = (raw: string): { ok: true; value: unknown } | { ok: false } => {
  try { return { ok: true, value: JSON.parse(raw) } } catch { return { ok: false } }
}

/** Reads a stored diary value (object from IndexedDB, or a JSON string from localStorage). Never throws, never loses data. */
export const parseDiaryValue = (value: unknown, now: () => number = Date.now): ParsedDiary => {
  const empty: ParsedDiary = { meals: [], notices: [], readOnly: false, corrupt: false, upgraded: false, backups: [] }
  if (value === undefined || value === null) return empty
  const json = typeof value === 'string' ? safeJson(value) : { ok: true as const, value }
  const top = json.ok ? topSchema.safeParse(json.value) : null
  if (!top?.success || top.data.version < 2) {
    const key = `corrupt-${now()}`
    return { ...empty, corrupt: true, backups: [{ key, value }], notices: [{ kind: 'diary_corrupt', backupKey: key }] }
  }
  const readOnly = top.data.version > DIARY_VERSION
  const notices: LoadNotice[] = readOnly ? [{ kind: 'diary_newer' }] : []
  const parsed: Meal[] = []
  const dropped: unknown[] = []
  for (const record of top.data.meals) {
    const meal = mealSchema.safeParse(record)
    if (meal.success) parsed.push(upgradeMeal(meal.data))
    else dropped.push(record)
  }
  const backups: ParsedDiary['backups'] = []
  if (dropped.length) {
    const key = `dropped-${now()}`
    backups.push({ key, value: dropped })
    notices.push({ kind: 'records_dropped', count: dropped.length, backupKey: key })
  }
  const { meals, renamed } = renameDuplicates(parsed)
  if (renamed) notices.push({ kind: 'duplicates_renamed', count: renamed })
  return {
    meals,
    notices,
    rev: top.data.rev,
    readOnly,
    corrupt: false,
    upgraded: !readOnly && (top.data.version < DIARY_VERSION || renamed > 0 || dropped.length > 0),
    backups,
  }
}

/** The original app (v1): a bare array in localStorage under 'tarelka-meals'. */
export const parseLegacyV1 = (raw: string, now: () => number = Date.now): ParsedDiary => {
  const json = safeJson(raw)
  const base: ParsedDiary = { meals: [], notices: [], readOnly: false, corrupt: false, upgraded: true, backups: [] }
  if (!json.ok || !Array.isArray(json.value)) {
    const key = `corrupt-${now()}`
    return { ...base, corrupt: true, upgraded: false, backups: [{ key, value: raw }], notices: [{ kind: 'diary_corrupt', backupKey: key }] }
  }
  const migrated: MigratedMeal[] = []
  const dropped: unknown[] = []
  for (const record of json.value) {
    const meal = migrateLegacyMeal(record)
    if (meal) migrated.push(upgradeMeal(meal))
    else dropped.push(record)
  }
  if (dropped.length) {
    const key = `dropped-${now()}`
    base.backups.push({ key, value: dropped })
    base.notices.push({ kind: 'records_dropped', count: dropped.length, backupKey: key })
  }
  const { meals, renamed } = renameDuplicates(migrated)
  if (renamed) base.notices.push({ kind: 'duplicates_renamed', count: renamed })
  base.notices.push({ kind: 'migrated', count: meals.length })
  return { ...base, meals }
}

type DiaryWrite = { value: unknown; removedPhotoIds?: string[] }
type DiaryChange = (stored: unknown) => DiaryWrite | undefined

/** Where the diary lives. IndexedDB commits the diary and released photo IDs together. */
export type DiaryBackend = {
  kind: 'indexeddb' | 'local' | 'memory'
  read(): Promise<unknown>
  /** change(stored) returns the value to write, or undefined to leave storage as is. Rejects when storage refused. */
  update(change: DiaryChange): Promise<void>
  putBackup(key: string, value: unknown): Promise<void>
}

export const indexedDbDiaryBackend = (): DiaryBackend => ({
  kind: 'indexeddb',
  read: () => idbRequest<unknown>(STORE_KV, 'readonly', (store) => store.get(DIARY_DB_KEY)),
  update: async (change) => {
    const db = await openTarelkaDb()
    try {
      await new Promise<void>((resolve, reject) => {
        const transaction = db.transaction([STORE_KV, STORE_PHOTOS], 'readwrite')
        const store = transaction.objectStore(STORE_KV)
        const photos = transaction.objectStore(STORE_PHOTOS)
        const get = store.get(DIARY_DB_KEY)
        get.onsuccess = () => {
          try {
            const next = change(get.result)
            if (next === undefined) return
            store.put(next.value, DIARY_DB_KEY)
            for (const id of next.removedPhotoIds ?? []) photos.delete(id)
          } catch (error) {
            transaction.abort()
            reject(error)
          }
        }
        transaction.oncomplete = () => resolve()
        transaction.onerror = () => reject(transaction.error)
        transaction.onabort = () => reject(transaction.error ?? new Error('aborted'))
      })
    } finally {
      db.close()
    }
  },
  putBackup: async (key, value) => { await idbRequest(STORE_KV, 'readwrite', (store) => store.put(value, key)) },
})

/** Fallback when IndexedDB is not available (old WebView, private mode): the same format in localStorage. */
export const localDiaryBackend = (kv: KV): DiaryBackend => ({
  kind: 'local',
  read: async () => {
    const raw = kv.getItem(KEYS.diary)
    if (raw === null) return undefined
    const json = safeJson(raw)
    return json.ok ? json.value : raw
  },
  update: async (change) => {
    const raw = kv.getItem(KEYS.diary)
    const json = raw === null ? undefined : safeJson(raw)
    const next = change(json === undefined ? undefined : json.ok ? json.value : raw)
    if (next === undefined) return
    // An IndexedDB photo can still exist if opening just the diary failed. Keep the reference for retry.
    if (next.removedPhotoIds?.length && hasIndexedDb()) throw new Error('Photo changes require the IndexedDB diary')
    kv.setItem(KEYS.diary, JSON.stringify(next.value))
  },
  putBackup: async (key, value) => { kv.setItem(`${KEYS.corruptPrefix}${key}`, typeof value === 'string' ? value : JSON.stringify(value)) },
})

export const memoryDiaryBackend = (initial?: unknown): DiaryBackend & { value: unknown; backups: Map<string, unknown>; failWrites: boolean } => {
  const backend = {
    kind: 'memory' as const,
    value: initial,
    backups: new Map<string, unknown>(),
    failWrites: false,
    read: async () => structuredClone(backend.value),
    update: async (change: DiaryChange) => {
      const next = change(structuredClone(backend.value))
      if (next === undefined) return
      if (backend.failWrites) throw new DOMException('quota', 'QuotaExceededError')
      backend.value = structuredClone(next.value)
    },
    putBackup: async (key: string, value: unknown) => {
      if (backend.failWrites) throw new DOMException('quota', 'QuotaExceededError')
      backend.backups.set(key, structuredClone(value))
    },
  }
  return backend
}

export const createDiaryBackend = (kv: KV): DiaryBackend => (hasIndexedDb() ? indexedDbDiaryBackend() : localDiaryBackend(kv))

const stripTransient = (meals: MigratedMeal[]): Meal[] => meals.map((meal) => {
  const { legacyImage: _legacyImage, ...rest } = meal
  void _legacyImage
  return rest
})

export const diaryValue = (meals: MigratedMeal[], rev: string) => ({ version: DIARY_VERSION, rev, meals: stripTransient(meals) })

const writeBackups = async (backend: DiaryBackend, backups: ParsedDiary['backups']) => {
  for (const backup of backups) await backend.putBackup(backup.key, backup.value)
}

/**
 * Opens the diary: IndexedDB first; otherwise moves the old localStorage diary (v2/v3) there and removes it from
 * localStorage; otherwise reads the original v1 array (its photos are moved by the app, then it is removed).
 * Damaged data is copied aside first; if the copy fails the diary opens read-only, so nothing is ever overwritten.
 */
export const openDiary = async (kv: KV, primary: DiaryBackend = createDiaryBackend(kv), now: () => number = Date.now): Promise<LoadedDiary> => {
  let backend = primary
  let stored: unknown
  try {
    stored = await backend.read()
  } catch {
    backend = localDiaryBackend(kv)
    stored = await backend.read()
  }
  const guard = async (parsed: ParsedDiary): Promise<ParsedDiary> => {
    if (!parsed.backups.length) return parsed
    try {
      await writeBackups(backend, parsed.backups)
      return parsed
    } catch {
      return { ...parsed, readOnly: true, notices: [...parsed.notices, { kind: 'backup_failed' }] }
    }
  }
  if (stored !== undefined) return { ...(await guard(parseDiaryValue(stored, now))), legacyPending: false, backend }

  if (backend.kind !== 'local') {
    const oldRaw = kv.getItem(KEYS.diary)
    if (oldRaw !== null) {
      const parsed = await guard(parseDiaryValue(oldRaw, now))
      if (parsed.readOnly) return { ...parsed, legacyPending: false, backend: localDiaryBackend(kv) }
      if (parsed.corrupt) {
        kv.removeItem(KEYS.diary)
        return { ...parsed, legacyPending: false, backend }
      }
      const rev = newId('rev')
      try {
        await backend.update(() => ({ value: diaryValue(parsed.meals, rev) }))
        kv.removeItem(KEYS.diary)
        return { ...parsed, rev, upgraded: false, legacyPending: false, backend }
      } catch {
        // IndexedDB refused: keep working from localStorage, nothing lost.
        return { ...parsed, legacyPending: false, backend: localDiaryBackend(kv) }
      }
    }
  }

  const legacyRaw = kv.getItem(KEYS.legacyMeals)
  if (legacyRaw === null) return { ...parseDiaryValue(undefined), legacyPending: false, backend }
  const parsed = await guard(parseLegacyV1(legacyRaw, now))
  if (parsed.corrupt && !parsed.readOnly) kv.removeItem(KEYS.legacyMeals)
  return { ...parsed, legacyPending: !parsed.corrupt, backend }
}

export type DiaryState = { rev?: string; meals: MigratedMeal[] }

export type CommitResult =
  | { ok: true; state: DiaryState; external: boolean; removedPhotoIds: string[] }
  | { ok: false; reason: 'unchanged' | 'failed' | 'conflict' | 'photo_cleanup_failed' }

const storedRev = (stored: unknown) => (stored && typeof stored === 'object' && typeof (stored as { rev?: unknown }).rev === 'string' ? (stored as { rev: string }).rev : undefined)

/**
 * The only way the diary changes. change() gets the CURRENT records: ours, or - if another tab wrote meanwhile - the stored ones,
 * so a second window never wipes the first one's records. Runs inside one IndexedDB transaction.
 */
export const commitDiary = async (backend: DiaryBackend, state: DiaryState, change: (meals: MigratedMeal[]) => MigratedMeal[] | null, makeRev: () => string = () => newId('rev')): Promise<CommitResult> => {
  let outcome: CommitResult = { ok: false, reason: 'unchanged' }
  let removingPhotos = false
  try {
    await backend.update((stored) => {
      let base = state.meals
      let external = false
      const rev = storedRev(stored)
      if (stored !== undefined && rev !== state.rev) {
        const current = parseDiaryValue(stored)
        if (current.readOnly || current.corrupt) { outcome = { ok: false, reason: 'conflict' }; return undefined }
        base = current.meals
        external = true
      }
      const next = change(base)
      if (!next) return undefined
      const nextRev = makeRev()
      const retained = new Set(next.map((meal) => meal.photoId))
      const removedPhotoIds = [...new Set(base.map((meal) => meal.photoId))]
        .filter((id): id is string => Boolean(id) && !retained.has(id))
      removingPhotos = removedPhotoIds.length > 0
      outcome = { ok: true, state: { rev: nextRev, meals: next }, external, removedPhotoIds }
      return { value: diaryValue(next, nextRev), removedPhotoIds }
    })
  } catch {
    return { ok: false, reason: removingPhotos ? 'photo_cleanup_failed' : 'failed' }
  }
  return outcome
}

/** Sync reader of the old localStorage diary (v2/v3, then v1). Kept for tests and tools; the app uses openDiary. */
export const loadDiary = (kv: KV, now: () => number = Date.now): ParsedDiary & { legacyPending: boolean } => {
  const raw = kv.getItem(KEYS.diary)
  if (raw !== null) return { ...parseDiaryValue(raw, now), legacyPending: false }
  const legacy = kv.getItem(KEYS.legacyMeals)
  return legacy === null ? { ...parseDiaryValue(undefined), legacyPending: false } : { ...parseLegacyV1(legacy, now), legacyPending: true }
}

export const loadGoals = (kv: KV): { goals: Goals; notice?: LoadNotice } => {
  const raw = kv.getItem(KEYS.goals)
  if (raw === null) return { goals: DEFAULT_GOALS }
  const json = safeJson(raw)
  const parsed = json.ok ? goalsSchema.safeParse(json.value) : null
  if (parsed?.success) return { goals: parsed.data }
  return { goals: DEFAULT_GOALS, notice: { kind: 'goals_reset' } }
}

export const saveGoals = (kv: KV, goals: Goals): boolean => {
  try { kv.setItem(KEYS.goals, JSON.stringify(goals)); return true } catch { return false }
}

export const loadLocale = (kv: KV): Locale | undefined => loadSettings(kv).settings.locale

export const saveLocale = (kv: KV, locale: Locale) => {
  saveSettings(kv, { ...loadSettings(kv).settings, locale })
}
