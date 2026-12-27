import { z } from 'zod'
import { emptyNutrition } from '@/lib/nutrition'
import { isPlausibleNutrition } from '@/lib/plausibility'
import type { Nutrition } from '@/types/nutrition'
import { withDeadline } from './deadline'
import { wireNutritionSchema } from './schema'
import { RecognizerResponseError, RecognizerUnavailableError, isUnavailable } from './types'

export const SCAN_TIMEOUT_MS = 120_000

/** What the host's scanBarcode must resolve to. null = the user closed the scanner. Tarelka makes no network calls for barcodes. */
export const wireBarcodeSchema = z.object({
  barcode: z.string().regex(/^[0-9A-Za-z-]{4,32}$/),
  name: z.string().trim().min(1).max(120).optional(),
  per100: wireNutritionSchema.optional(),
  portionGrams: z.number().finite().gt(0).max(3000).optional(),
})

/** implausible: the values per 100 g are physically impossible; the user sees a warning and must correct them. */
export type BarcodeResult = { barcode: string; name?: string; nutrition?: Nutrition; portion?: number; implausible?: boolean }

export type BarcodeScanner = (options: { locale: string; signal?: AbortSignal }) => Promise<BarcodeResult | null>

export const parseBarcodeResult = (raw: unknown): BarcodeResult | null => {
  if (raw === null || raw === undefined) return null
  const parsed = wireBarcodeSchema.safeParse(raw)
  if (!parsed.success) throw new RecognizerResponseError('barcode_format', `barcode: ${parsed.error.issues[0]?.path.join('.') ?? 'format'}`)
  const { barcode, name, per100, portionGrams } = parsed.data
  return { barcode, name, nutrition: per100 ? { ...emptyNutrition(), ...per100 } : undefined, portion: portionGrams, implausible: per100 ? !isPlausibleNutrition(per100) : undefined }
}

/** Wraps the host function: passes a signal, gives up after 2 minutes, validates the answer, maps "no network" to RecognizerUnavailableError. */
export const createHostBarcodeScanner = (scan: (options: { locale: string; signal: AbortSignal }) => Promise<unknown>, timeoutMs = SCAN_TIMEOUT_MS): BarcodeScanner => async ({ locale, signal }) => {
  let raw: unknown
  try {
    raw = await withDeadline((hostSignal) => scan({ locale, signal: hostSignal }), { signal, timeoutMs, onTimeout: () => new RecognizerUnavailableError('timeout') })
  } catch (error) {
    if (isUnavailable(error) && !(error instanceof RecognizerUnavailableError)) throw new RecognizerUnavailableError('provider_down')
    throw error
  }
  return parseBarcodeResult(raw)
}

/** Test/dev double: returns the given answers in order. */
export const mockBarcodeScanner = (answers: unknown[]): BarcodeScanner => {
  let index = 0
  return async () => parseBarcodeResult(answers[Math.min(index++, answers.length - 1)])
}
