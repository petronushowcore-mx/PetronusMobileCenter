import { DISHES } from '@/data/foods'
import type { Prediction } from '@/types/nutrition'

export const MIN_DISH_CONFIDENCE = 0.45

export const dishPredictions = (raw: unknown): Prediction[] => {
  if (!Array.isArray(raw)) return []
  const dishes = new Map<string, number>()
  for (const candidate of raw) {
    if (!candidate || typeof candidate !== 'object') continue
    const { label, score } = candidate
    if (typeof label !== 'string' || label === 'manual_meal' || !Object.hasOwn(DISHES, label)) continue
    if (!Number.isFinite(score) || score < 0 || score > 1) continue
    dishes.set(label, Math.max(dishes.get(label) ?? 0, score))
  }
  return Array.from(dishes, ([label, score]) => ({ label, score })).sort((a, b) => b.score - a.score).slice(0, 3)
}

export const shouldAutoAcceptPrediction = (predictions: Prediction[]) => {
  const best = predictions[0]
  return Boolean(best && Number.isFinite(best.score) && best.score >= MIN_DISH_CONFIDENCE && best.score <= 1)
}

export const createRequestGate = (onPending?: (pending: boolean) => void) => {
  let current = 0
  return {
    next: () => {
      current += 1
      onPending?.(true)
      return current
    },
    invalidate: () => {
      current += 1
      onPending?.(false)
    },
    isCurrent: (requestId: number) => requestId === current,
  }
}

// Keep the current meal intact until the latest file has actually decoded.
export const preparePhoto = async (
  gate: ReturnType<typeof createRequestGate>,
  decode: () => Promise<string>,
  replaceDraft: (photo: string) => void,
  showError: (message: string) => void,
) => {
  const requestId = gate.next()
  let photo: string
  try {
    photo = await decode()
  } catch (error) {
    if (!gate.isCurrent(requestId)) return
    gate.invalidate()
    showError(error instanceof Error ? error.message : 'Could not open photo')
    return
  }
  if (!gate.isCurrent(requestId)) return
  gate.invalidate()
  replaceDraft(photo)
}
