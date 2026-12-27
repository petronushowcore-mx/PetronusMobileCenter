import 'fake-indexeddb/auto'
import { persistDiary, upsertMeal } from './diary'
import { createCoreRecords } from './coreExport'
import { calculateLabelPortion } from './label'
import { formatAmount, sumNutrition } from './nutrition'
import { deletePhotoIfUnused, getPhoto, putPhoto } from './photoStore'
import { describe, expect, it } from 'vitest'
import { DEFAULT_GOALS } from '@/data/foods'
import type { Meal, StoredState } from '@/types/nutrition'
import { resetDiary, clearStoredState, DiaryConflict, LEGACY_GOALS_KEY, LEGACY_MEALS_KEY, readStoredState, STATE_KEY, writeStoredState } from './storage'

class MemoryStorage {
  values = new Map<string, string>()
  getItem(key: string) { return this.values.get(key) ?? null }
  setItem(key: string, value: string) { this.values.set(key, value) }
  removeItem(key: string) { this.values.delete(key) }
}

const meal: Meal = {
  id: 'meal-1',
  date: '2026-01-15',
  createdAt: '2026-01-15T09:00:00.000Z',
  type: 'Lunch',
  name: 'Test meal',
  items: [{
    id: 'item-1',
    name: 'Food',
    grams: 100,
    nutrition: { calories: 100, protein: 5, fat: 3, carbs: 10, fiber: 1, sugar: 2, saturatedFat: 1, salt: 0.2 },
    source: 'custom',
  }],
}

describe('versioned local storage', () => {
  it('keeps a shared image until the final reference is removed and never guesses on read failure', async () => {
    const storage = new MemoryStorage()
    const photoId = 'shared-photo'
    await putPhoto(photoId, 'data:image/png;base64,QQ==')
    const first = { ...meal, photoId }
    const second = { ...first, id: 'meal-2' }
    const state: StoredState = { schemaVersion: 2, meals: [first, second], goals: DEFAULT_GOALS }
    writeStoredState(storage, state)
    writeStoredState(storage, { ...state, meals: [second] })
    await deletePhotoIfUnused(storage, photoId)
    expect(await getPhoto(photoId)).not.toBeNull()
    storage.setItem(STATE_KEY, '{')
    await expect(deletePhotoIfUnused(storage, photoId)).rejects.toThrow(/references/)
    expect(await getPhoto(photoId)).not.toBeNull()
    writeStoredState(storage, { ...state, meals: [] })
    await deletePhotoIfUnused(storage, photoId)
    expect(await getPhoto(photoId)).toBeNull()
  })

  it.each(['{}', 'null', '{broken'])('opens recovery for corrupted current storage: %s', (raw) => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, raw)
    const result = readStoredState(storage)
    expect(result.status).toBe('corrupted')
    expect(result.rawBackup).toContain(raw)
  })

  it('keeps the original v2 backup when photo migration is required', () => {
    const storage = new MemoryStorage()
    const raw = JSON.stringify({ schemaVersion: 2, meals: [{ ...meal, image: 'data:image/png;base64,QQ==' }], goals: DEFAULT_GOALS }, null, 2)
    storage.setItem(STATE_KEY, raw)
    const initial = readStoredState(storage)
    expect(initial.migrated).toBe(true)
    expect(JSON.parse(initial.rawBackup ?? '{}').current).toBe(raw)
    expect(storage.getItem(STATE_KEY)).toBe(raw)
  })

  it.each([STATE_KEY, LEGACY_MEALS_KEY, LEGACY_GOALS_KEY])('rejects a stale reset after another tab changes %s', key => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, '{broken')
    const initial = readStoredState(storage)
    storage.setItem(key, 'changed')
    const before = [...storage.values]
    expect(() => clearStoredState(storage, initial.rawBackup)).toThrow(DiaryConflict)
    expect(() => clearStoredState(storage, undefined)).toThrow(DiaryConflict)
    expect([...storage.values]).toEqual(before)
  })

  it('clears only a previously read, unchanged diary after confirmation', () => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, '{broken')
    storage.setItem(LEGACY_GOALS_KEY, '{}')
    storage.setItem(LEGACY_MEALS_KEY, '[]')
    clearStoredState(storage, readStoredState(storage).rawBackup)
    expect(readStoredState(storage).status).toBe('empty')
  })

  it('migrates a valid legacy diary and goals', () => {
    const storage = new MemoryStorage()
    storage.setItem(LEGACY_MEALS_KEY, JSON.stringify([meal]))
    storage.setItem(LEGACY_GOALS_KEY, JSON.stringify(DEFAULT_GOALS))
    const result = readStoredState(storage)
    expect(result.status).toBe('ok')
    expect(result.migrated).toBe(true)
    expect(result.state).toEqual({ schemaVersion: 2, meals: [meal], goals: DEFAULT_GOALS })
  })

  it('does not silently accept invalid legacy records', () => {
    const storage = new MemoryStorage()
    storage.setItem(LEGACY_MEALS_KEY, '{}')
    expect(readStoredState(storage).status).toBe('corrupted')
  })

  it('writes a valid v2 envelope and removes legacy keys', () => {
    const storage = new MemoryStorage()
    storage.setItem(LEGACY_MEALS_KEY, 'old')
    const state: StoredState = { schemaVersion: 2, meals: [meal], goals: DEFAULT_GOALS }
    writeStoredState(storage, state)
    expect(readStoredState(storage).state).toEqual(state)
    expect(storage.getItem(LEGACY_MEALS_KEY)).toBeNull()
  })
})

describe('committed diary snapshots', () => {
  const snapshot: StoredState = { schemaVersion: 2, meals: [meal], goals: DEFAULT_GOALS }
  const next = { ...meal, date: '2026-01-16', createdAt: '2026-01-16T09:00:00Z' }

  for (const [key, field] of [[STATE_KEY, 'current'], [LEGACY_MEALS_KEY, 'meals']] as const) {
    it(key + ' recovers cross-day duplicate IDs with original bytes', () => {
      const storage = new MemoryStorage()
      const encode = (meals: Meal[]) => JSON.stringify(key === STATE_KEY ? { ...snapshot, meals } : meals)
      const valid = [meal, { ...next, id: 'meal-2' }]
      storage.setItem(key, encode(valid))
      expect(readStoredState(storage).state.meals).toEqual(valid)
      const raw = encode([meal, next])
      storage.setItem(key, raw)
      const result = readStoredState(storage)
      expect(result.status).toBe('corrupted')
      expect(result.migrated).toBe(false)
      expect(JSON.parse(result.rawBackup ?? '{}')[field]).toBe(raw)
      expect(storage.getItem(key)).toBe(raw)
    })
  }

  it('rejects a duplicate ID before replacing the saved diary', () => {
    const storage = new MemoryStorage()
    const revision = writeStoredState(storage, snapshot)
    const duplicate = { ...snapshot, meals: [meal, next] }
    expect(() => writeStoredState(storage, duplicate, revision)).toThrow('ID')
    expect(storage.getItem(STATE_KEY)).toBe(revision)
  })

  it('validates SQL offset limits on diary write and reload', () => {
    const storage = new MemoryStorage()
    const withOffset = (dayOffsetMinutes: number) => ({ ...snapshot, meals: [{ ...meal, dayOffsetMinutes }] })
    for (const offset of [-720, 840]) {
      writeStoredState(storage, withOffset(offset))
      expect(readStoredState(storage).state).toEqual(withOffset(offset))
    }
    const revision = storage.getItem(STATE_KEY)
    for (const offset of [-721, 841, 0.5]) {
      const invalid = withOffset(offset)
      expect(() => writeStoredState(storage, invalid)).toThrow()
      expect(storage.getItem(STATE_KEY)).toBe(revision)
      const raw = JSON.stringify(invalid)
      const result = readStoredState({ getItem: key => key === STATE_KEY ? raw : null })
      expect(result.status).toBe('corrupted')
      expect(JSON.parse(result.rawBackup ?? '{}').current).toBe(raw)
    }
  })

  it('distinguishes known UTC and mixed offsets after diary reload', () => {
    const storage = new MemoryStorage()
    const utc = { ...meal, dayOffsetMinutes: 0 }
    const other = { ...next, id: 'meal-2', dayOffsetMinutes: 60 }
    writeStoredState(storage, { ...snapshot, meals: [utc, other, { ...next, id: 'meal-3', dayOffsetMinutes: -210 }] })
    const state = readStoredState(storage).state
    const rows = createCoreRecords(state.meals, state.goals)
    expect(rows).toHaveLength(34)
    for (const row of rows) {
      const date = row.external_id.slice(0, 10)
      expect(row.occurred_at).toBe(date + 'T00:00:00+00:00')
      expect(row.payload.time_precision).toBe('day')
      expect(row.payload.day_offset_known).toBe(date === meal.date)
    }
  })

  it('accepts fractional goals on reload and rejects invalid calendar days', () => {
    const storage = new MemoryStorage()
    const goals = { calories: 2000, proteinPercent: 20.08, fatPercent: 44.87, carbsPercent: 35.05 }
    writeStoredState(storage, { ...snapshot, goals })
    expect(readStoredState(storage).state.goals).toEqual(goals)
    storage.setItem(STATE_KEY, JSON.stringify({ ...snapshot, meals: [{ ...meal, date: '2026-02-31' }] }))
    expect(readStoredState(storage).status).toBe('corrupted')
  })

  it('retains the original record on a stale write from another tab', async () => {
    const storage = new MemoryStorage()
    const revision = await persistDiary(storage, snapshot, null)
    await expect(persistDiary(storage, { ...snapshot, meals: [] }, null)).rejects.toThrow('another tab')
    expect(storage.getItem(STATE_KEY)).toBe(revision)
  })

  it('rolls back a staged photo when localStorage refuses the new diary', async () => {
    const storage = new MemoryStorage()
    const revision = await persistDiary(storage, snapshot, null)
    const photo = { id: 'temporary-photo', image: 'data:image/png;base64,QQ==' }
    storage.setItem = () => { throw new Error('quota') }
    const changed = { ...snapshot, meals: [{ ...meal, id: 'meal-2', photoId: photo.id }] }
    await expect(persistDiary(storage, changed, revision, photo)).rejects.toThrow('quota')
    expect(await getPhoto(photo.id)).toBeNull()
    expect(readStoredState(storage).state).toEqual(snapshot)
  })

  it('updates the same meal after edits and appends a different meal', () => {
    const changed = { ...meal, items: [{ ...meal.items[0], grams: 350 }] }
    const updated = upsertMeal([meal], changed)
    expect(updated).toEqual([changed])
    expect(upsertMeal(updated, { ...meal, id: 'another' })).toHaveLength(2)
  })
})

describe('confirmed reset', () => {
  it('refuses a stale confirmation before touching any image', async () => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, '{bad')
    const backup = readStoredState(storage).rawBackup
    storage.setItem(LEGACY_MEALS_KEY, '[]')
    let calls = 0
    await expect(resetDiary(storage, backup, async () => { calls++ })).rejects.toThrow(DiaryConflict)
    expect(calls).toBe(0)
    expect(storage.values.size).toBe(2)
  })

  it('keeps the original and a retry path if clearing media fails', async () => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, '{bad')
    storage.setItem(LEGACY_MEALS_KEY, '[]')
    const before = readStoredState(storage)
    await expect(resetDiary(storage, before.rawBackup, async () => { throw new Error('abort') })).rejects.toThrow('abort')
    const retry = readStoredState(storage)
    expect(retry.rawBackup).toBe(before.rawBackup)
    expect(retry.message).toMatch(/Reset incomplete/)
    expect(() => writeStoredState(storage, retry.state)).toThrow(DiaryConflict)
    await resetDiary(storage, retry.rawBackup, async () => {})
    expect(readStoredState(storage).status).toBe('empty')
  })

  it('keeps recovery visible if removal of the final marker fails', async () => {
    const storage = new MemoryStorage()
    storage.setItem(STATE_KEY, '{bad')
    const remove = storage.removeItem.bind(storage)
    storage.removeItem = key => {
      if (key === 'tarelka-reset-pending-v1') throw new Error('denied')
      remove(key)
    }
    await expect(resetDiary(storage, readStoredState(storage).rawBackup, async () => {})).rejects.toThrow('denied')
    expect(storage.getItem(STATE_KEY)).toBeNull()
    expect(readStoredState(storage).message).toMatch(/Reset incomplete/)
    storage.removeItem = remove
    await resetDiary(storage, readStoredState(storage).rawBackup, async () => {})
    expect(storage.values.size).toBe(0)
  })
})

it('round trips a missing field without setting a mask on old entries', () => {
  const storage = new MemoryStorage()
  const item = { ...meal.items[0], nutrition: { ...meal.items[0].nutrition, sugar: 0 } }
  const state: StoredState = { schemaVersion: 2, goals: DEFAULT_GOALS,
    meals: [{ ...meal, items: [item, { ...item, id: 'gap', missingNutrients: ['sugar'] }, { ...item, id: 'zero', missingNutrients: [] }] }] }
  writeStoredState(storage, state)
  const restored = readStoredState(storage)
  expect(restored.status).toBe('ok')
  if (restored.status !== 'ok') throw new Error('Expected a valid diary')
  const items = restored.state.meals[0].items
  expect(items[0]).not.toHaveProperty('missingNutrients')
  expect(items[1].missingNutrients).toEqual(['sugar'])
  expect(items[2].missingNutrients).toEqual([])
  expect(() => writeStoredState(new MemoryStorage(), {
    ...state, meals: [{ ...meal, items: [{ ...item, missingNutrients: ['salt'] }] }],
  })).toThrow()
})

it('preserves a trace from the label through storage, display and daily export', () => {
  const storage = new MemoryStorage()
  const label = calculateLabelPortion('100ml', { ...meal.items[0].nutrition, salt: 0.04 }, '1 ml', 1)
  const item: Meal['items'][number] = {
    ...meal.items[0], grams: label.grams, nutrition: label.snapshotNutrition, missingNutrients: [],
  }
  writeStoredState(storage, { schemaVersion: 2, goals: DEFAULT_GOALS, meals: [{ ...meal, items: [item] }] })
  const restored = readStoredState(storage)
  expect(restored.status).toBe('ok')
  const saved = restored.state.meals[0].items
  expect(saved[0].nutrition.salt).toBe(0.04)
  expect(formatAmount(sumNutrition(saved).salt)).toBe('<0,1')
  const rows = createCoreRecords(restored.state.meals, DEFAULT_GOALS, { synthetic: true })
  expect(rows.find(row => row.external_id.endsWith(':total:salt')))
    .toMatchObject({ type: 'nutrition_total', value: 0.0004, unit: 'g', payload: { coverage: { complete: true } } })
  expect(rows[0]).toMatchObject({ payload: { nutrition: { salt: 0.0004 } } })
})
