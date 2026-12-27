/** One IndexedDB database for the module: full photos (v1) and the diary + backups (v2). */
export const DB_NAME = 'tarelka'
export const DB_VERSION = 2
export const STORE_PHOTOS = 'photos'
export const STORE_KV = 'kv'

export const hasIndexedDb = () => {
  try { return typeof indexedDB !== 'undefined' && indexedDB !== null } catch { return false }
}

export const openTarelkaDb = (): Promise<IDBDatabase> => new Promise((resolve, reject) => {
  const request = indexedDB.open(DB_NAME, DB_VERSION)
  request.onupgradeneeded = () => {
    const db = request.result
    for (const name of [STORE_PHOTOS, STORE_KV]) if (!db.objectStoreNames.contains(name)) db.createObjectStore(name)
  }
  request.onsuccess = () => {
    const db = request.result
    db.onversionchange = () => db.close()
    resolve(db)
  }
  request.onerror = () => reject(request.error)
})

/** One transaction on one store; resolves with the request result when the transaction commits. */
export const idbRequest = async <T>(store: string, mode: IDBTransactionMode, run: (objectStore: IDBObjectStore) => IDBRequest<T>): Promise<T> => {
  const db = await openTarelkaDb()
  try {
    return await new Promise<T>((resolve, reject) => {
      const transaction = db.transaction(store, mode)
      const request = run(transaction.objectStore(store))
      transaction.oncomplete = () => resolve(request.result)
      transaction.onerror = () => reject(transaction.error)
      transaction.onabort = () => reject(transaction.error ?? new Error('aborted'))
    })
  } finally {
    db.close()
  }
}
