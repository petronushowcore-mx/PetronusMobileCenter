import { STORE_PHOTOS, hasIndexedDb, idbRequest } from './idb'

/** Full photos live on the device (IndexedDB), not in localStorage. Only small thumbnails go into the diary record. */
export type PhotoStore = {
  put(id: string, dataUrl: string): Promise<void>
  get(id: string): Promise<string | undefined>
  delete(id: string): Promise<void>
}

export const memoryPhotoStore = (): PhotoStore & { data: Map<string, string> } => {
  const data = new Map<string, string>()
  return {
    data,
    put: async (id, dataUrl) => { data.set(id, dataUrl) },
    get: async (id) => data.get(id),
    delete: async (id) => { data.delete(id) },
  }
}

const tx = <T>(mode: IDBTransactionMode, run: (store: IDBObjectStore) => IDBRequest<T>) => idbRequest(STORE_PHOTOS, mode, run)

export const indexedDbPhotoStore = (): PhotoStore => ({
  put: async (id, dataUrl) => { await tx('readwrite', (store) => store.put(dataUrl, id)) },
  get: async (id) => {
    const value = await tx<unknown>('readonly', (store) => store.get(id))
    return typeof value === 'string' ? value : undefined
  },
  delete: async (id) => { await tx('readwrite', (store) => store.delete(id)) },
})

export const createPhotoStore = (): PhotoStore => {
  return hasIndexedDb() ? indexedDbPhotoStore() : memoryPhotoStore()
}
