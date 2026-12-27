import { isDishCode, isProductCode } from '@/data/foods'
import { newId } from '@/lib/nutrition'
import type { PhotoStore } from '@/storage/photoStore'
import { errorCode, isPaidAttempt, isUnavailable, type FoodRecognizer, type RecognitionResult } from '@/recognition/types'
import type { Locale, Meal, MealItem } from '@/types/nutrition'

/** Provider answered with something unusable: give up after this many calls. */
export const MAX_ATTEMPTS = 3
/** Provider down / no answer in time (the call may still be billed): give up after this many calls. */
export const MAX_UNAVAILABLE_ATTEMPTS = 5
/** Wait before the next call for the same record: 1, 5, 15, 60, 180 minutes. */
export const BACKOFF_MINUTES = [1, 5, 15, 60, 180] as const

export const backoffMs = (attempts: number) => BACKOFF_MINUTES[Math.max(0, Math.min(attempts, BACKOFF_MINUTES.length) - 1)] * 60_000

export const itemsFromRecognition = (result: RecognitionResult): MealItem[] => result.items.map((item) => {
  const local = isProductCode(item.code) ? item.code : undefined
  return { id: newId(local ?? 'provider'), productId: local, label: local ? undefined : item.name, grams: item.grams, nutrition: item.per100, source: 'provider' }
})

export const dishFromRecognition = (result: RecognitionResult) => isDishCode(result.dishCode) && result.dishCode !== 'manual_meal'
  ? { dishCode: result.dishCode, dishLabel: undefined }
  : { dishCode: 'provider', dishLabel: result.dishName }

/** Counted automatically only when confident AND physically plausible; otherwise the user confirms. */
export const isAccepted = (result: RecognitionResult, threshold: number) =>
  result.confidence >= threshold && !result.implausible && !result.usesReferencePortions && !result.unmatchedFoods?.length

/** Applies a provider result to a meal: counted when accepted, otherwise left for the user to confirm (never auto-accepted). */
export const applyRecognition = (meal: Meal, result: RecognitionResult, threshold: number, now = new Date()): Meal => ({
  ...meal,
  ...dishFromRecognition(result),
  items: itemsFromRecognition(result),
  confidence: result.usesReferencePortions ? undefined : result.confidence,
  unmatchedFoods: result.unmatchedFoods,
  provider: result.provider,
  status: isAccepted(result, threshold) ? 'done' : 'review',
  nutritionSource: 'provider',
  lastError: undefined,
  nextAttemptAt: undefined,
  updatedAt: now.toISOString(),
})

/** One failed provider call: counted, backed off, and given up after the limit. */
export const failedAttempt = (meal: Meal, code: string, limit: number, now = new Date()): Meal => {
  const attempts = (meal.attempts ?? 0) + 1
  if (attempts >= limit) return { ...meal, attempts, lastError: code, status: 'failed', nextAttemptAt: undefined }
  return { ...meal, attempts, lastError: code, status: 'pending', nextAttemptAt: new Date(now.getTime() + backoffMs(attempts)).toISOString() }
}

export type QueueDeps = {
  recognizer: FoodRecognizer
  photos: PhotoStore
  threshold: number
  locale: Locale
  knownDishCodes?: string[]
  now?: () => Date
  /** Manual "count now" or the host saying the provider is ready: ignore the backoff wait (limits still apply). */
  force?: boolean
}

/** What a record looked like when the queue took it: the result is applied only if it is still the same record. */
export type QueueBasis = { photoId?: string; updatedAt?: string }

export type QueueRun = {
  meals: Meal[]
  /** Records the run changed (counted, failed, backed off). */
  changed: number
  /** Records counted (done or review). */
  counted: number
  stillPending: number
  stoppedBy?: 'unavailable'
  basis: Map<string, QueueBasis>
}

/**
 * Counts pending meals in order. A record waiting for its backoff is skipped, so one dead record does not block the rest.
 * A free "unavailable" (no host, host says not available) stops the run without counting; a paid one (provider down, timeout)
 * counts as an attempt with backoff and then stops the run, so a dead provider is not hammered.
 */
export const processQueue = async (meals: Meal[], deps: QueueDeps, signal?: AbortSignal): Promise<QueueRun> => {
  const now = deps.now ?? (() => new Date())
  const next = [...meals]
  const basis = new Map<string, QueueBasis>()
  let changed = 0
  let counted = 0
  let stoppedBy: QueueRun['stoppedBy']
  for (let index = 0; index < next.length; index += 1) {
    const meal = next[index]
    if (meal.status !== 'pending') continue
    if (signal?.aborted) break
    if (!deps.force && meal.nextAttemptAt && Date.parse(meal.nextAttemptAt) > now().getTime()) continue
    basis.set(meal.id, { photoId: meal.photoId, updatedAt: meal.updatedAt })
    let photo: string | undefined
    try { photo = meal.photoId ? await deps.photos.get(meal.photoId) : undefined } catch { photo = undefined }
    if (!photo) {
      next[index] = { ...meal, status: 'failed', lastError: 'no_photo', nextAttemptAt: undefined }
      changed += 1
      continue
    }
    try {
      const result = await deps.recognizer.recognize({ image: photo, locale: deps.locale, knownDishCodes: deps.knownDishCodes }, signal)
      next[index] = applyRecognition(meal, result, deps.threshold, now())
      changed += 1
      counted += 1
    } catch (error) {
      if (error instanceof DOMException && error.name === 'AbortError') break
      if (isUnavailable(error)) {
        stoppedBy = 'unavailable'
        if (isPaidAttempt(error)) { next[index] = failedAttempt(meal, 'unavailable', MAX_UNAVAILABLE_ATTEMPTS, now()); changed += 1 }
        break
      }
      const code = errorCode(error)
      next[index] = failedAttempt(meal, code, code === 'not_food' || code === 'unrecognized' ? 1 : MAX_ATTEMPTS, now())
      changed += 1
    }
  }
  return { meals: next, changed, counted, stillPending: next.filter((meal) => meal.status === 'pending').length, stoppedBy, basis }
}

/**
 * Merges a queue run into the CURRENT diary (the user may have edited while the call was in flight).
 * A result is applied only to a record that is still pending with the same photo and the same updatedAt; otherwise it is dropped.
 */
export const mergeQueueRun = (current: Meal[], run: Pick<QueueRun, 'meals' | 'basis'>): { meals: Meal[]; applied: number; dropped: number } => {
  const updated = new Map(run.meals.map((meal) => [meal.id, meal]))
  let applied = 0
  let dropped = 0
  const meals = current.map((meal) => {
    const base = run.basis.get(meal.id)
    const result = updated.get(meal.id)
    if (!base || !result || result === meal) return meal
    if (meal.status !== 'pending' || meal.photoId !== base.photoId || meal.updatedAt !== base.updatedAt) { dropped += 1; return meal }
    applied += 1
    return result
  })
  return { meals, applied, dropped }
}

/** Manual "count now": records that gave up because the provider was down get a fresh set of attempts. */
export const reviveUnavailable = (meals: Meal[]): Meal[] => meals.map((meal) => (meal.status === 'failed' && meal.lastError === 'unavailable' && meal.photoId
  ? { ...meal, status: 'pending', attempts: 0, nextAttemptAt: undefined, lastError: undefined }
  : meal))

export const isRetryable = (meal: Meal) => meal.status === 'pending' || (meal.status === 'failed' && meal.lastError === 'unavailable' && Boolean(meal.photoId))
