import type { OfferJournalObservation } from '@/lib/journalObservations'
import { withDeadline } from './deadline'
import type { DescribePhoto } from './describedPhoto'
import type { FeedbackSender } from './feedback'
import type { HostPhotoRequest } from './hostPhoto'
import type { MealDictation, MealTranscriber } from './mealSpeech'
import { parseWireResult } from './schema'
import { RecognizerUnavailableError, isUnavailable, type FoodRecognizer, type RecognitionInput, type RecognitionResult } from './types'

export const RECOGNIZE_TIMEOUT_MS = 45_000
export const AVAILABILITY_TIMEOUT_MS = 5_000

/**
 * Contract for the MCC host (WebView bridge or embedding page). The host owns the provider, its keys and the network call;
 * Tarelka only hands over the photo and validates the answer. Keys never live in this code or in git.
 * The bridge is injected BEFORE the page loads (addJavascriptInterface / addDocumentStartJavaScript). A late bridge must
 * dispatch 'tarelka:provider-ready' on window; Tarelka then re-reads window.__TARELKA_HOST__.
 */
export type TarelkaHost = {
  providerName?: string
  /**
   * Return the wire result (see schema.ts) or throw. Throw { kind: 'unavailable' } when there is no network/provider.
   * options.signal is aborted when the user cancels or Tarelka stops waiting (45 s): stop the provider request then.
   */
  recognize?: (input: RecognitionInput, options: { signal: AbortSignal }) => Promise<unknown>
  /** Alternative for a local vision engine that supplies visible food labels without nutrition. */
  describePhoto?: DescribePhoto
  /** Answer within 5 s, otherwise it counts as "not available" (free, not an attempt). */
  isAvailable?: () => boolean | Promise<boolean>
  confidenceThreshold?: number
  locale?: string
  /** Optional: host camera barcode scanner (wire format in barcode.ts). Without it the barcode button is hidden. */
  scanBarcode?: (options: { locale: string; signal: AbortSignal }) => Promise<unknown>
  /** Optional direct camera. A null result means that the user closed the camera. */
  capturePhoto?: HostPhotoRequest
  /** Optional system photo picker. A null result means that the user canceled. */
  pickPhoto?: HostPhotoRequest
  /** Optional native speech capture and recognition. A null result means that the user canceled. */
  dictateMeal?: MealDictation
  /** Optional speech engine. Receives one recording only after the user starts and stops dictation. */
  transcribeMeal?: MealTranscriber
  /** Optional feedback transport. The host returns a receipt for the exact draft ID. */
  sendFeedback?: FeedbackSender
  /** Optional owner-enabled import of one persisted journal observation into the native vault. */
  offerJournalObservation?: OfferJournalObservation
  /** Optional: 'light' | 'dark' | 'auto'. 'auto' or absent = prefers-color-scheme. Change at runtime with the 'tarelka:theme' event. */
  theme?: string
}

/** Whether there is network is decided by the host (it owns the connection); navigator.onLine is not consulted here. */
export const createHostRecognizer = (host: TarelkaHost, timeoutMs = RECOGNIZE_TIMEOUT_MS, availabilityTimeoutMs = AVAILABILITY_TIMEOUT_MS): FoodRecognizer => ({
  id: host.providerName ? `host:${host.providerName}` : 'host',
  async recognize(input: RecognitionInput, signal?: AbortSignal): Promise<RecognitionResult> {
    if (host.isAvailable) {
      const available = await withDeadline(() => host.isAvailable!(), { signal, timeoutMs: availabilityTimeoutMs, onTimeout: () => new RecognizerUnavailableError('no_provider', 'isAvailable timeout') })
      if (!available) throw new RecognizerUnavailableError('no_provider')
    }
    let raw: unknown
    try {
      if (!host.recognize) throw new RecognizerUnavailableError('no_provider')
      const recognize = host.recognize.bind(host)
      raw = await withDeadline((hostSignal) => recognize(input, { signal: hostSignal }), { signal, timeoutMs, onTimeout: () => new RecognizerUnavailableError('timeout') })
    } catch (error) {
      if (isUnavailable(error) && !(error instanceof RecognizerUnavailableError)) throw new RecognizerUnavailableError('provider_down')
      if (error instanceof TypeError && /fetch|network/i.test(error.message)) throw new RecognizerUnavailableError('provider_down', error.message)
      throw error
    }
    return parseWireResult(raw, this.id)
  },
})
