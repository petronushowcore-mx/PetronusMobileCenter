import { readStoredState, withDiaryLock, type StorageLike } from './storage'
import type { Meal } from '@/types/nutrition'

const DB_NAME = 'tarelka-media'
const STORE_NAME = 'photos'
let databasePromise: Promise<IDBDatabase> | null = null

type PhotoRecord = { owner: string; id: string; blob: Blob; createdAt: string }

export const dataUrlToBlob = (dataUrl: string): Blob => {
  const match = /^data:(image\/[a-zA-Z0-9.+-]+);base64,(.+)$/s.exec(dataUrl)
  if (!match) throw new Error('Invalid photo format')
  const binary = atob(match[2])
  const bytes = new Uint8Array(binary.length)
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index)
  return new Blob([bytes], { type: match[1] })
}

const openDatabase = () => {
  if (!databasePromise) {
    databasePromise = new Promise<IDBDatabase>((resolve, reject) => {
      if (typeof indexedDB === 'undefined') {
        reject(new Error('IndexedDB is unavailable in this browser'))
        return
      }
      const request = indexedDB.open(DB_NAME, 1)
      request.onupgradeneeded = () => {
        if (!request.result.objectStoreNames.contains(STORE_NAME)) {
          request.result.createObjectStore(STORE_NAME, { keyPath: 'id' })
        }
      }
      request.onsuccess = () => resolve(request.result)
      request.onerror = () => reject(request.error ?? new Error('Could not open photo storage'))
      request.onblocked = () => reject(new Error('Another tab is blocking the photo storage upgrade'))
    }).catch((error) => {
      databasePromise = null
      throw error
    })
  }
  return databasePromise
}

const complete = (transaction: IDBTransaction) => new Promise<void>((resolve, reject) => {
  transaction.oncomplete = () => resolve()
  transaction.onerror = () => reject(transaction.error ?? new Error('Photo storage error'))
  transaction.onabort = () => reject(transaction.error ?? new Error('Photo operation cancelled'))
})

// Also works on local HTTP origins where randomUUID may be unavailable.
const operationId = () => crypto.getRandomValues(new Uint32Array(4)).join('-')

const photoRecord = (id: string, dataUrl: string): PhotoRecord => ({
  owner: operationId(), id, blob: dataUrlToBlob(dataUrl), createdAt: new Date().toISOString(),
})

// A rollback may run after a different tab has reused a key. Compare the
// operation ID and delete in the same transaction, including for a single photo.
const rollbackPhotos = async (records: Pick<PhotoRecord, 'id' | 'owner'>[]) => {
  if (!records.length) return
  const database = await openDatabase()
  const transaction = database.transaction(STORE_NAME, 'readwrite')
  const done = complete(transaction)
  const store = transaction.objectStore(STORE_NAME)
  for (const { id, owner } of records) {
    const current = store.get(id)
    current.onsuccess = () => {
      if (current.result?.owner === owner) store.delete(id)
    }
  }
  await done
}

const putPhotos = async (records: PhotoRecord[], migrating?: Map<string, Meal>, alternates?: Map<string, string>) => {
  if (!records.length) return
  const database = await openDatabase()
  const transaction = database.transaction(STORE_NAME, 'readwrite')
  const done = complete(transaction)
  const store = transaction.objectStore(STORE_NAME)
  for (const record of records) {
    // All probes and writes share the write lock. Never overwrite an existing
    // photo, even if a previous interrupted migration left the expected ID.
    const exists = store.getKey(record.id)
    exists.onsuccess = () => {
      try {
        if (exists.result === undefined) {
          store.put(record)
        } else {
          const meal = migrating?.get(record.id)
          if (!meal) {
            transaction.abort()
            return
          }
          record.id = alternates?.get(record.id) ?? 'photo-' + operationId()
          meal.photoId = record.id
          store.add(record)
        }
      } catch {
        transaction.abort()
      }
    }
  }
  await done
}

// One pending batch per diary. The caller holds the same Web Lock from
// recovery through publication. Never infer ownership from a filename.
const PENDING = 'tarelka-pending-photos-v1'
type Claim = Pick<PhotoRecord, 'id' | 'owner'>

export const photoJournal = (storage: StorageLike) =>
  typeof navigator !== 'undefined' && navigator.locks ? storage : undefined

export const recoverPendingPhotos = async (storage?: StorageLike) => {
  if (!storage) return
  const raw = storage.getItem(PENDING)
  if (raw === null) return
  const current = readStoredState(storage)
  if (current.status !== 'ok' && current.status !== 'empty') throw new Error('Check your diary before restoring photos.')
  const claims: unknown = JSON.parse(raw)
  if (!Array.isArray(claims) || claims.length > 20000 || !claims.every(
    (row): row is Claim => row && typeof row.id === 'string' && typeof row.owner === 'string' && /^\d+(-\d+){3}$/.test(row.owner),
  )) throw new Error('The photo migration log is corrupt.')
  const linked = new Set(current.state.meals.filter(meal => !meal.image).map(meal => meal.photoId))
  await rollbackPhotos(claims.filter(row => !linked.has(row.id)))
  if (storage.getItem(PENDING) === raw) storage.removeItem(PENDING)
}

const undoUnpublished = async (records: PhotoRecord[]) => {
  try {
    await rollbackPhotos(records)
  } catch {
    throw new Error('Could not save your diary. The browser could not confirm deletion of the new photo.')
  }
}

// Write the IDs (including the alternate for a busy key) before any Blob.
// A failed cleanup leaves the claim for the next launch. Once the diary
// is committed, failure to remove the journal must never undo that commit.
const publishPhotos = async <T>(
  records: PhotoRecord[], publish: () => T, storage?: StorageLike, targets?: Map<string, Meal>,
) => {
  if (!records.length) return publish()
  const alternates = new Map<string, string>()
  if (storage) {
    await recoverPendingPhotos(storage)
    const claims: Claim[] = []
    for (const { id, owner } of records) {
      claims.push({ id, owner })
      if (targets) {
        const alternate = 'photo-' + operationId()
        alternates.set(id, alternate)
        claims.push({ id: alternate, owner })
      }
    }
    storage.setItem(PENDING, JSON.stringify(claims))
  }
  let staged = false
  let committed = false
  try {
    await putPhotos(records, targets, alternates)
    staged = true
    const result = publish()
    committed = result !== false
    return result
  } finally {
    if (staged && !committed) await undoUnpublished(records)
    try {
      storage?.removeItem(PENDING)
    } catch {
      // The next recovery checks the committed references before removing any Blob.
    }
  }
}

export const publishDiaryPhoto = (photo: { id: string; image: string }, publish: () => string, storage: StorageLike) =>
  publishPhotos([photoRecord(photo.id, photo.image)], publish, photoJournal(storage))

export const putPhoto = async (id: string, dataUrl: string) => {
  const records = [photoRecord(id, dataUrl)]
  await putPhotos(records)
  return () => rollbackPhotos(records)
}

export const getPhoto = async (id: string): Promise<Blob | null> => {
  const database = await openDatabase()
  const transaction = database.transaction(STORE_NAME, 'readonly')
  const request = transaction.objectStore(STORE_NAME).get(id)
  const result = await new Promise<PhotoRecord | undefined>((resolve, reject) => {
    request.onsuccess = () => resolve(request.result as PhotoRecord | undefined)
    request.onerror = () => reject(request.error ?? new Error('Could not read the photo'))
  })
  return result?.blob ?? null
}

export const deletePhoto = async (id: string) => {
  const database = await openDatabase()
  const transaction = database.transaction(STORE_NAME, 'readwrite')
  transaction.objectStore(STORE_NAME).delete(id)
  await complete(transaction)
}

// A second meal can still reference this image. Read the committed diary under
// the same lock as publication, since another tab may have saved in the meantime.
export const deletePhotoIfUnused = (storage: Pick<StorageLike, 'getItem'>, id: string) =>
  withDiaryLock(async () => {
    const saved = readStoredState(storage)
    if (saved.status !== 'ok' || saved.migrated) throw new Error('Could not check photo references.')
    if (!saved.state.meals.some(meal => meal.photoId === id)) await deletePhoto(id)
  })

export const clearPhotos = async (storage?: StorageLike) => {
  const database = await openDatabase()
  const transaction = database.transaction(STORE_NAME, 'readwrite')
  transaction.objectStore(STORE_NAME).clear()
  await complete(transaction)
  storage?.removeItem(PENDING)
}

export const migrateLegacyPhotos = async (
  meals: Meal[],
  publish?: (next: Meal[]) => boolean,
  storage?: StorageLike,
) => {
  const targets = new Map<string, Meal>()
  const migrated = meals.map((meal) => ({ ...meal }))
  const records: PhotoRecord[] = []
  const occupied = new Set<string>()
  for (const meal of migrated) {
    if (!meal.image && meal.photoId) occupied.add(meal.photoId)
  }
  for (const meal of migrated) {
    if (!meal.image) continue
    const photoId = meal.photoId ?? `photo-${meal.id}`
    if (occupied.has(photoId)) throw new Error('Duplicate photo ID in the diary.')
    occupied.add(photoId)
    targets.set(photoId, meal)
    records.push(photoRecord(photoId, meal.image))
    meal.photoId = photoId
    delete meal.image
  }
  await publishPhotos(records, () => publish ? publish(migrated) : true, storage, targets)
  return migrated
}
