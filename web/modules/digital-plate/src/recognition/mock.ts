import { parseWireResult } from './schema'
import { RecognizerUnavailableError, type FoodRecognizer, type RecognitionInput, type RecognitionResult } from './types'
import type { WireResult } from './schema'

export const MOCK_CAESAR: WireResult = {
  dish: { name: 'Caesar salad with chicken', code: 'caesar_salad' },
  confidence: 0.91,
  items: [
    { name: 'Chicken breast', code: 'chicken', grams: 90, per100: { calories: 165, protein: 31, fat: 3.6, carbs: 0 } },
    { name: 'Lettuce', code: 'lettuce', grams: 120, per100: { calories: 15, protein: 1.4, fat: 0.2, carbs: 2.9, fiber: 1.3 } },
    { name: 'Croutons', code: 'bread', grams: 30, per100: { calories: 265, protein: 9, fat: 3.2, carbs: 49 } },
    { name: 'Caesar dressing', grams: 25, per100: { calories: 450, protein: 2, fat: 47, carbs: 4, salt: 2.5 } },
  ],
  alternatives: [{ name: 'Greek salad', code: 'greek_salad', confidence: 0.05 }],
  model: 'mock-1',
}

export const MOCK_LOW: WireResult = {
  dish: { name: 'Lasagna', code: 'lasagna' },
  confidence: 0.18,
  items: [{ name: 'Lasagna', grams: 300, per100: { calories: 165, protein: 9, fat: 7, carbs: 16 } }],
  alternatives: [{ name: 'Borscht', code: 'borscht', confidence: 0.12 }, { name: 'Pizza', code: 'pizza', confidence: 0.1 }],
  model: 'mock-1',
}

export type MockMode = 'ok' | 'low' | 'offline' | 'invalid' | ((input: RecognitionInput) => unknown)

/** Deterministic provider for tests and local development. Never used in a production build unless the host injects it. */
export class MockRecognizer implements FoodRecognizer {
  readonly id = 'mock'
  calls = 0
  mode: MockMode
  private delayMs: number
  constructor(mode: MockMode = 'ok', delayMs = 0) {
    this.mode = mode
    this.delayMs = delayMs
  }

  async recognize(input: RecognitionInput, signal?: AbortSignal): Promise<RecognitionResult> {
    this.calls += 1
    if (this.delayMs) await new Promise((resolve, reject) => {
      const timer = setTimeout(resolve, this.delayMs)
      signal?.addEventListener('abort', () => { clearTimeout(timer); reject(new DOMException('aborted', 'AbortError')) })
    })
    if (this.mode === 'offline') throw new RecognizerUnavailableError('offline')
    if (this.mode === 'invalid') return parseWireResult({ dish: {}, confidence: 3 }, this.id)
    if (typeof this.mode === 'function') return parseWireResult(this.mode(input), this.id)
    return parseWireResult(this.mode === 'low' ? MOCK_LOW : MOCK_CAESAR, this.id)
  }
}
