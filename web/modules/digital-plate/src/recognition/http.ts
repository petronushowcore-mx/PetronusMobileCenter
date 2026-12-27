import { parseWireResult } from './schema'
import { RecognizerResponseError, RecognizerUnavailableError, type FoodRecognizer, type RecognitionInput, type RecognitionResult } from './types'

/**
 * Generic HTTP adapter: POST {image, locale, knownDishCodes} as JSON to an endpoint owned by the host (for example a local MCC proxy).
 * No API key is accepted here on purpose: authentication is added by the host side of the endpoint.
 */
export const createHttpRecognizer = (endpoint: string, fetchImpl: typeof fetch = (...args) => fetch(...args), timeoutMs = 45000): FoodRecognizer => ({
  id: 'http',
  async recognize(input: RecognitionInput, signal?: AbortSignal): Promise<RecognitionResult> {
    if (typeof navigator !== 'undefined' && navigator.onLine === false) throw new RecognizerUnavailableError('offline')
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(new RecognizerUnavailableError('timeout')), timeoutMs)
    signal?.addEventListener('abort', () => controller.abort(signal.reason))
    let response: Response
    try {
      response = await fetchImpl(endpoint, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify(input),
        signal: controller.signal,
        credentials: 'omit',
      })
    } catch (error) {
      if (signal?.aborted) throw error
      if (controller.signal.aborted) throw new RecognizerUnavailableError('timeout')
      throw new RecognizerUnavailableError('provider_down', error instanceof Error ? error.message : undefined)
    } finally {
      clearTimeout(timer)
    }
    if (response.status === 429 || response.status >= 500) throw new RecognizerUnavailableError('provider_down', `HTTP ${response.status}`)
    if (!response.ok) throw new RecognizerResponseError('http', `HTTP ${response.status}`)
    let body: unknown
    try { body = await response.json() } catch { throw new RecognizerResponseError('not_json', 'response is not JSON') }
    return parseWireResult(body, this.id)
  },
})
