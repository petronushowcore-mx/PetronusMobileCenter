/**
 * Lookup tables keyed by codes that may come from outside (provider answer, import file).
 * Null prototype: "__proto__", "constructor", "toString" are not inherited keys, and reads go through Object.hasOwn.
 */
export const table = <T>(entries: Record<string, T>): Record<string, T> => Object.assign(Object.create(null) as Record<string, T>, entries)

export const own = <T>(source: Record<string, T>, key: string | undefined | null): T | undefined =>
  typeof key === 'string' && Object.hasOwn(source, key) ? source[key] : undefined
