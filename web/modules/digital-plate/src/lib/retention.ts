import type { Meal } from '@/types/nutrition'

export const RETENTION_OPTIONS = [7, 30, 90, 365, null] as const
export const DEFAULT_RETENTION_DAYS = 30
const DAY_MS = 24 * 60 * 60 * 1000

export type CleanupPlan = { meals: Meal[]; deletePhotoIds: string[] }

/**
 * Full photos older than the retention period are removed; the diary keeps the thumbnail.
 * Records still waiting for the provider (pending) keep their photo: without it they cannot be counted.
 * days === null means "never delete".
 */
export const planPhotoCleanup = (meals: Meal[], days: number | null, now: Date = new Date()): CleanupPlan => {
  if (days === null || !Number.isFinite(days) || days <= 0) return { meals, deletePhotoIds: [] }
  const limit = now.getTime() - days * DAY_MS
  const deletePhotoIds: string[] = []
  const next = meals.map((meal) => {
    if (!meal.photoId || meal.status === 'pending') return meal
    const created = Date.parse(meal.createdAt)
    if (!Number.isFinite(created) || created > limit) return meal
    deletePhotoIds.push(meal.photoId)
    const { photoId: _photoId, ...rest } = meal
    void _photoId
    return { ...rest, photoPurgedAt: now.toISOString() }
  })
  return deletePhotoIds.length ? { meals: next, deletePhotoIds } : { meals, deletePhotoIds }
}

/** Would a photo of this record already be past the retention period? (Used on import: such photos are not restored.) */
export const isPastRetention = (meal: Pick<Meal, 'createdAt' | 'status'>, days: number | null, now: Date = new Date()): boolean => {
  if (days === null || !Number.isFinite(days) || days <= 0 || meal.status === 'pending') return false
  const created = Date.parse(meal.createdAt)
  return Number.isFinite(created) && created <= now.getTime() - days * DAY_MS
}
