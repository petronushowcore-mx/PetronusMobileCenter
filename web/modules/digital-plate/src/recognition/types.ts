import type { Locale, Nutrition } from '@/types/nutrition'

/** Input given to any provider. The photo stays on the device; only this request goes to the provider chosen by the host (MCC). */
export type RecognitionInput = {
  /** JPEG data URL of the meal photo (already downscaled on the device). */
  image: string
  locale: Locale
  /** Optional hint codes of local dishes, so a provider can answer with a known code. */
  knownDishCodes?: string[]
}

export type RecognizedItem = {
  name: string
  /** Optional local product code (see data/foods.ts). */
  code?: string
  grams: number
  /** Per 100 g. */
  per100: Nutrition
}

export type RecognitionAlternative = { name: string; code?: string; confidence: number }

/** Provider-independent result. confidence is 0..1. */
export type RecognitionResult = {
  dishName: string
  dishCode?: string
  confidence: number
  items: RecognizedItem[]
  alternatives: RecognitionAlternative[]
  provider: string
  model?: string
  /** Weights came from catalogue defaults. They need owner review. */
  usesReferencePortions?: boolean
  /** Visible labels which had no matching reference data. */
  unmatchedFoods?: string[]
  /** Some item has physically impossible values per 100 g (see lib/plausibility): never counted automatically. */
  implausible?: boolean
}

export interface FoodRecognizer {
  /** Stable name of the provider/adapter, stored with the meal. */
  readonly id: string
  recognize(input: RecognitionInput, signal?: AbortSignal): Promise<RecognitionResult>
}

/** No network, no provider configured, provider down/busy: the meal goes to the "waiting for calculation" queue. */
export type UnavailableReason = 'offline' | 'no_provider' | 'provider_down' | 'timeout'

export class RecognizerUnavailableError extends Error {
  readonly kind = 'unavailable' as const
  readonly reason: UnavailableReason
  constructor(reason: UnavailableReason, message?: string) {
    super(message ?? reason)
    this.reason = reason
    this.name = 'RecognizerUnavailableError'
  }
}

/** Provider answered, but the answer is unusable (bad format, refused image). Retrying the same photo will not help much. */
/** Codes shown to the user through i18n (error.detail.*); the technical message stays in the console only. */
export const RESPONSE_ERROR_CODES = ['invalid_response', 'not_json', 'http', 'barcode_format', 'not_food', 'unrecognized'] as const
export type ResponseErrorCode = (typeof RESPONSE_ERROR_CODES)[number]

export class RecognizerResponseError extends Error {
  readonly kind = 'response' as const
  readonly code: ResponseErrorCode
  constructor(code: ResponseErrorCode, message: string = code) {
    super(message)
    this.code = code
    this.name = 'RecognizerResponseError'
  }
}

/**
 * A call that reached (or may have reached) the paid provider: the host said "down", or we gave up waiting.
 * No host / host says "not available" / no network before the call are free and are not counted.
 */
export const isPaidAttempt = (error: RecognizerUnavailableError) => error.reason === 'provider_down' || error.reason === 'timeout'

export const errorCode = (error: unknown): ResponseErrorCode | 'unknown' =>
  error instanceof RecognizerResponseError ? error.code : 'unknown'

export const isUnavailable = (error: unknown): error is RecognizerUnavailableError =>
  error instanceof RecognizerUnavailableError || (typeof error === 'object' && error !== null && (error as { kind?: string }).kind === 'unavailable')
