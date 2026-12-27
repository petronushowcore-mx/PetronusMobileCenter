/** Warn when the origin uses this share of its storage quota. */
export const STORAGE_WARN_RATIO = 0.8

type StorageLike = { estimate?: () => Promise<{ usage?: number; quota?: number }>; persist?: () => Promise<boolean>; persisted?: () => Promise<boolean> }

export const isStorageHigh = (estimate?: { usage?: number; quota?: number }): boolean =>
  Boolean(estimate && typeof estimate.usage === 'number' && typeof estimate.quota === 'number' && estimate.quota > 0 && estimate.usage / estimate.quota >= STORAGE_WARN_RATIO)

export const checkStorageHigh = async (storage: StorageLike | undefined = typeof navigator === 'undefined' ? undefined : navigator.storage): Promise<boolean> => {
  try { return isStorageHigh(await storage?.estimate?.()) } catch { return false }
}

/** Ask the browser not to evict the diary under storage pressure. Best effort: the answer is up to the browser/WebView. */
export const requestPersistentStorage = async (storage: StorageLike | undefined = typeof navigator === 'undefined' ? undefined : navigator.storage): Promise<boolean> => {
  try {
    if (await storage?.persisted?.()) return true
    return (await storage?.persist?.()) ?? false
  } catch {
    return false
  }
}
