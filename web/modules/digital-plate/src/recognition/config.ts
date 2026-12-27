import { createHostBarcodeScanner, type BarcodeScanner } from './barcode'
import { createDescribedPhotoRecognizer } from './describedPhoto'
import { createHostRecognizer, type TarelkaHost } from './hostBridge'
import { createHostPhotoCapture, type PhotoCapture } from './hostPhoto'
import { createHttpRecognizer } from './http'
import { sendLocalFeedback, type FeedbackSender } from './feedback'
import type { MealDictation, MealTranscriber } from './mealSpeech'
import { transcribeLocalMealSpeech } from './mealSpeechHttp'
import { MockRecognizer } from './mock'
import { RecognizerUnavailableError, type FoodRecognizer } from './types'
import type { Theme } from '@/types/nutrition'

export const DEFAULT_CONFIDENCE_THRESHOLD = 0.55

export type TarelkaConfig = {
  recognizer: FoodRecognizer
  confidenceThreshold: number
  hostLocale?: string
  source: 'injected' | 'host' | 'http' | 'dev-mock' | 'none'
  /** Present only when the host (or injection) provides a scanner. */
  scanBarcode?: BarcodeScanner
  capturePhoto?: PhotoCapture
  pickPhoto?: PhotoCapture
  dictateMeal?: MealDictation
  transcribeMeal?: MealTranscriber
  sendFeedback?: FeedbackSender
  theme: Theme
}

export const parseTheme = (value: unknown): Theme | undefined => (value === 'light' || value === 'dark' || value === 'auto' ? value : undefined)

/** The host may change the theme at runtime: window.dispatchEvent(new CustomEvent('tarelka:theme', { detail: 'dark' })). */
export const THEME_EVENT = 'tarelka:theme'

/** A host that injects the bridge late dispatches this on window; Tarelka rebuilds its config (provider, scanner, theme) and resumes the queue. */
export const PROVIDER_READY_EVENT = 'tarelka:provider-ready'

declare global {
  interface Window {
    __TARELKA_HOST__?: TarelkaHost
  }
}

/** Used when nothing is configured: every recognition goes to the waiting queue. */
export const noProviderRecognizer: FoodRecognizer = {
  id: 'none',
  recognize: async () => { throw new RecognizerUnavailableError('no_provider') },
}

type Injected = Partial<Pick<TarelkaConfig, 'recognizer' | 'confidenceThreshold' | 'scanBarcode' | 'capturePhoto' | 'pickPhoto' | 'dictateMeal' | 'theme' | 'transcribeMeal' | 'sendFeedback'>>
let injected: Injected | null = null

/** Programmatic injection for an embedding host (MCC) that bundles Tarelka as a module. Call before rendering, or dispatch PROVIDER_READY_EVENT after it. */
export const configureTarelka = (config: Injected | null) => { injected = config }

export const parseThreshold = (value: unknown): number | undefined => {
  const number = typeof value === 'string' && value.trim() !== '' ? Number(value) : value
  return typeof number === 'number' && Number.isFinite(number) && number > 0 && number < 1 ? number : undefined
}

type Env = Record<string, string | undefined>

export const resolveConfig = (env: Env = import.meta.env as unknown as Env, win: Window | undefined = typeof window === 'undefined' ? undefined : window): TarelkaConfig => {
  const host = win?.__TARELKA_HOST__
  const threshold = parseThreshold(injected?.confidenceThreshold) ?? parseThreshold(host?.confidenceThreshold) ?? parseThreshold(env.VITE_TARELKA_CONFIDENCE_THRESHOLD) ?? DEFAULT_CONFIDENCE_THRESHOLD
  const scanBarcode = injected?.scanBarcode ?? (host && typeof host.scanBarcode === 'function' ? createHostBarcodeScanner(host.scanBarcode.bind(host)) : undefined)
  const capturePhoto = injected?.capturePhoto ?? (typeof host?.capturePhoto === 'function' ? createHostPhotoCapture(host.capturePhoto.bind(host)) : undefined)
  const pickPhoto = injected?.pickPhoto ?? (typeof host?.pickPhoto === 'function' ? createHostPhotoCapture(host.pickPhoto.bind(host)) : undefined)
  const dictateMeal = injected?.dictateMeal ?? (typeof host?.dictateMeal === 'function' ? host.dictateMeal.bind(host) : undefined)
  const theme = parseTheme(injected?.theme) ?? parseTheme(host?.theme) ?? 'auto'
  const localSpeech = import.meta.env.VITE_TARELKA_LOCAL_SPEECH === '1' ? transcribeLocalMealSpeech : undefined
  const transcribeMeal = injected?.transcribeMeal ?? (typeof host?.transcribeMeal === 'function' ? host.transcribeMeal.bind(host) : localSpeech)
  const localFeedback = import.meta.env.VITE_TARELKA_LOCAL_FEEDBACK === '1' ? sendLocalFeedback : undefined
  const sendFeedback = injected?.sendFeedback ?? (typeof host?.sendFeedback === 'function' ? host.sendFeedback.bind(host) : localFeedback)
  const extra = { scanBarcode, capturePhoto, pickPhoto, dictateMeal, transcribeMeal, sendFeedback, theme, hostLocale: host?.locale }
  if (injected?.recognizer) return { recognizer: injected.recognizer, confidenceThreshold: threshold, source: 'injected', ...extra }
  if (host && typeof host.recognize === 'function') return { recognizer: createHostRecognizer(host), confidenceThreshold: threshold, source: 'host', ...extra }
  if (typeof host?.describePhoto === 'function') {
    const recognizer = createDescribedPhotoRecognizer(host.describePhoto.bind(host), {
      providerName: host.providerName,
      isAvailable: typeof host.isAvailable === 'function' ? host.isAvailable.bind(host) : undefined,
    })
    return { recognizer, confidenceThreshold: threshold, source: 'host', ...extra }
  }
  // Dev-only adapters: import.meta.env.DEV is false in the production build, so the HTTP adapter and the mock are not in dist.
  if (import.meta.env.DEV && env.VITE_TARELKA_RECOGNIZER_URL) return { recognizer: createHttpRecognizer(env.VITE_TARELKA_RECOGNIZER_URL), confidenceThreshold: threshold, source: 'http', ...extra }
  if (import.meta.env.DEV && env.VITE_TARELKA_DEV_MOCK === '1' && env.DEV) return { recognizer: new MockRecognizer('ok', 600), confidenceThreshold: threshold, source: 'dev-mock', ...extra }
  return { recognizer: noProviderRecognizer, confidenceThreshold: threshold, source: 'none', ...extra }
}
