import { describe, expect, it } from 'vitest'
import { createRequestGate, dishPredictions, preparePhoto, shouldAutoAcceptPrediction } from './analysis'
import { resizeImage } from './nutrition'

describe('analysis request gate', () => {
  it('ignores a result after reset or a newer request', () => {
    const gate = createRequestGate()
    const first = gate.next()
    expect(gate.isCurrent(first)).toBe(true)
    gate.invalidate()
    expect(gate.isCurrent(first)).toBe(false)
    const second = gate.next()
    expect(gate.isCurrent(first)).toBe(false)
    expect(gate.isCurrent(second)).toBe(true)
  })
})

describe('photo replacement', () => {
  it('keeps saving blocked until the last photo finishes, fails or is cancelled', async () => {
    const flags: boolean[] = []
    const gate = createRequestGate(value => flags.push(value))
    const accepted: string[] = []
    const errors: string[] = []
    let finish!: (value: string) => void
    const slow = new Promise<string>(resolve => { finish = resolve })
    const load = (decode: () => Promise<string>) =>
      preparePhoto(gate, decode, v => accepted.push(v), e => errors.push(e))
    const old = load(async () => 'late')
    const pending = load(() => slow)
    await old
    expect(flags.at(-1)).toBe(true)
    finish('chosen')
    await pending
    expect(flags.at(-1)).toBe(false)
    await load(async () => { throw new Error('invalid') })
    expect(flags.at(-1)).toBe(false)
    const cancelled = load(async () => 'cancelled')
    gate.invalidate()
    expect(flags.at(-1)).toBe(false)
    await cancelled
    expect(accepted).toEqual(['chosen'])
    expect(errors).toEqual(['invalid'])
  })

  it('keeps the existing meal, including the edited weight, if decoding fails', async () => {
    const gate = createRequestGate()
    const draft = { photo: 'old', items: [{ name: 'Apple', grams: 125 }] }
    const errors: string[] = []
    const replace = (photo: string) => {
      draft.photo = photo
      draft.items = []
    }
    const large = { size: 13 * 1024 * 1024, type: 'image/jpeg' } as File
    await preparePhoto(gate, () => resizeImage(large), replace, message => errors.push(message))
    expect(errors[0]).toContain('12 MB')
    expect(draft).toEqual({ photo: 'old', items: [{ name: 'Apple', grams: 125 }] })
  })

  it('accepts only the latest finished photo and ignores late success, failure and cancellation', async () => {
    const gate = createRequestGate()
    const accepted: string[] = []
    const errors: string[] = []
    let finish!: (value: string) => void
    const pending = new Promise<string>(resolve => { finish = resolve })
    const load = (decode: () => Promise<string>) =>
      preparePhoto(gate, decode, photo => accepted.push(photo), message => errors.push(message))
    const older = load(() => pending)
    expect(accepted).toEqual([])
    const failed = load(async () => { throw new Error('stale') })
    await load(async () => 'new')
    finish('old')
    await older
    await failed
    const cancelled = load(async () => 'cancelled')
    gate.invalidate()
    await cancelled
    expect(accepted).toEqual(['new'])
    expect(errors).toEqual([])
  })
})

describe('confidence threshold', () => {
  it('only offers real dishes with valid scores, ordered and deduplicated', () => {
    const invalid = [null, { label: 'toString', score: 1 }, { label: 'manual_meal', score: .99 },
      { label: 'pizza', score: NaN }, { label: 'pizza', score: 1.1 }, { label: 'sushi', score: -1 }]
    expect(dishPredictions(undefined)).toEqual([])
    expect(dishPredictions(invalid)).toEqual([])
    const low = { label: 'pizza', score: .11 }
    const high = { label: 'sushi', score: .45 }
    expect(dishPredictions([...invalid, low, high, { ...high, score: .02 }])).toEqual([high, low])
    expect(shouldAutoAcceptPrediction([{ ...high, score: 2 }])).toBe(false)
  })

  it('requires explicit selection below the threshold', () => {
    expect(shouldAutoAcceptPrediction([{ label: 'sushi', score: 0.06 }])).toBe(false)
    expect(shouldAutoAcceptPrediction([{ label: 'pizza', score: 0.45 }])).toBe(true)
    expect(shouldAutoAcceptPrediction([])).toBe(false)
  })
})
