import 'fake-indexeddb/auto'
import { afterEach, describe, expect, it } from 'vitest'
import type { Meal } from '@/types/nutrition'
import { clearPhotos, deletePhoto, getPhoto, migrateLegacyPhotos, putPhoto, recoverPendingPhotos } from './photoStore'

const PNG = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII='

const legacyMeal: Meal = {
  id: 'legacy-meal',
  date: '2026-01-15',
  createdAt: '2026-01-15T09:00:00.000Z',
  type: 'Lunch',
  name: 'Sample entry',
  image: PNG,
  items: [],
}

afterEach(async () => { await clearPhotos() })

describe('IndexedDB photo storage', () => {
  it('stores and deletes Blobs outside localStorage', async () => {
    await putPhoto('photo-test', PNG)
    const blob = await getPhoto('photo-test')
    expect(blob?.type).toBe('image/png')
    expect(blob?.size).toBeGreaterThan(0)
    await deletePhoto('photo-test')
    expect(await getPhoto('photo-test')).toBeNull()
  })

  it('reverts only this migration on refused or cancelled publication and permits retry', async () => {
    const input = [legacyMeal, { ...legacyMeal, id: 'other' }]
    await putPhoto('photo-other', 'data:image/png;base64,QQ==')
    let alternate = ''
    await expect(migrateLegacyPhotos(input, (next) => {
      alternate = next[1].photoId!
      throw new Error('quota')
    })).rejects.toThrow('quota')
    expect(alternate).not.toBe('photo-other')
    expect(await getPhoto(alternate)).toBeNull()
    expect(await getPhoto('photo-legacy-meal')).toBeNull()
    expect(await (await getPhoto('photo-other'))?.text()).toBe('A')
    await migrateLegacyPhotos(input, () => false)
    expect(await getPhoto('photo-legacy-meal')).toBeNull()
    const saved = await migrateLegacyPhotos(input, () => true)
    expect(saved[1].photoId).not.toBe('photo-other')
    expect((await getPhoto(saved[1].photoId!))?.size).toBeGreaterThan(1)
    expect(legacyMeal.image).toBe(PNG)
  })

  it('rejects an occupied ID and leaves a later replacement untouched on rollback', async () => {
    const undo = await putPhoto('busy', PNG)
    await expect(putPhoto('busy', 'data:image/png;base64,QQ==')).rejects.toThrow()
    expect((await getPhoto('busy'))?.size).toBeGreaterThan(1)
    await deletePhoto('busy')
    await putPhoto('busy', 'data:image/png;base64,Qg==')
    await undo()
    expect(await (await getPhoto('busy'))?.text()).toBe('B')
  })

  it('migrates legacy data URLs and removes them from meal metadata', async () => {
    const [migrated] = await migrateLegacyPhotos([legacyMeal])
    expect(migrated.image).toBeUndefined()
    expect(migrated.photoId).toBe('photo-legacy-meal')
    expect((await getPhoto('photo-legacy-meal'))?.size).toBeGreaterThan(0)
  })
})

const memory = () => {
  const values = new Map<string, string>()
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value) },
    removeItem: (key: string) => { values.delete(key) },
  }
}

describe('interrupted photo publication', () => {
  const pending = 'tarelka-pending-photos-v1'
  it('reclaims a staged alternative without touching an occupied key or a replacement', async () => {
    const storage = memory()
    await putPhoto('photo-legacy-meal', 'data:image/png;base64,QQ==')
    let raw = ''
    const saved = await migrateLegacyPhotos([legacyMeal, { ...legacyMeal, id: 'b' }], () => {
      raw = storage.getItem(pending)!
      return true
    }, storage)
    expect(storage.getItem(pending)).toBeNull()
    storage.setItem(pending, raw)
    await deletePhoto('photo-b')
    await putPhoto('photo-b', 'data:image/png;base64,Qg==')
    await recoverPendingPhotos(storage)
    await recoverPendingPhotos(storage)
    expect(await getPhoto(saved[0].photoId!)).toBeNull()
    expect(await (await getPhoto('photo-legacy-meal'))?.text()).toBe('A')
    expect(await (await getPhoto('photo-b'))?.text()).toBe('B')
  })

  it('retains the referenced image if journal cleanup failed after publication', async () => {
    const storage = memory()
    const cleanup = storage.removeItem
    storage.removeItem = () => { throw new Error('denied') }
    const saved = await migrateLegacyPhotos([legacyMeal], meals => {
      storage.setItem('tarelka-state-v2', JSON.stringify({
        schemaVersion: 2, meals, goals: { calories: 2000, proteinPercent: 20, fatPercent: 30, carbsPercent: 50 },
      }))
      return true
    }, storage)
    expect(storage.getItem(pending)).toBeTruthy()
    storage.removeItem = cleanup
    await recoverPendingPhotos(storage)
    expect(storage.getItem(pending)).toBeNull()
    expect((await getPhoto(saved[0].photoId!))?.size).toBeGreaterThan(1)
  })

  it('does not open a photo transaction if the journal cannot be saved', async () => {
    const storage = memory()
    storage.setItem = () => { throw new Error('quota') }
    await expect(migrateLegacyPhotos([legacyMeal], () => true, storage)).rejects.toThrow('quota')
    expect(await getPhoto('photo-legacy-meal')).toBeNull()
  })

  it('does not clean up using a corrupted diary or invalid ownership data', async () => {
    const storage = memory()
    storage.setItem(pending, '[{}]')
    storage.setItem('tarelka-state-v2', '{')
    await expect(recoverPendingPhotos(storage)).rejects.toThrow('diary')
    storage.removeItem('tarelka-state-v2')
    await expect(recoverPendingPhotos(storage)).rejects.toThrow('corrupt')
    expect(storage.getItem(pending)).toBe('[{}]')
  })
})
