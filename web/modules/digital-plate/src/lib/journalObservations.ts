import { loadEatingJournal, type EatingJournal } from './eatingJournal'
import { PROVIDER_READY_EVENT } from '@/recognition/config'
import type { KV } from '@/storage/kv'

export type JournalObservation =
  | { kind: 'appetite'; record: EatingJournal['signals'][number] }
  | { kind: 'fasting'; record: EatingJournal['fasts'][number] }
  | { kind: 'measurement'; record: EatingJournal['measurements'][number] }

export type OfferJournalObservation = (
  entry: JournalObservation, options: { signal: AbortSignal },
) => Promise<'applied' | 'unchanged' | 'denied' | 'retry'>

function* observations(journal: EatingJournal): Generator<JournalObservation> {
  for (const record of journal.signals) yield { kind: 'appetite', record }
  for (const record of journal.fasts) if (record.endedAt !== undefined) yield { kind: 'fasting', record }
  for (const record of journal.measurements) yield { kind: 'measurement', record }
}

/** Only the Android host can acknowledge an observation. The owner's journal remains the retry source. */
export function connectJournalObservations(win: Window, kv: KV) {
  let controller = new AbortController()
  let host = win.__TARELKA_HOST__
  let offer = host?.offerJournalObservation
  let closed = false
  let denied = false
  let pending = false
  let running = false
  const encoder = new TextEncoder()
  const acknowledged = new Set<string>()

  async function drain() {
    try {
      while (pending && !closed && !denied) {
        pending = false
        const send = offer
        const receiver = host
        const current = controller.signal
        if (!send) continue
        // browserKV falls back to RAM if localStorage is unavailable.
        let storage: Storage
        try { storage = win.localStorage } catch { continue }
        if (storage !== kv) continue
        for (const entry of observations(loadEatingJournal(storage))) {
          if (current.aborted) break
          const key = JSON.stringify(entry)
          if (acknowledged.has(key) || encoder.encode(key).length > 4096) continue
          let status: Awaited<ReturnType<OfferJournalObservation>>
          try { status = await send.call(receiver, entry, { signal: current }) } catch { status = 'retry' }
          if (current.aborted) break
          if (status === 'applied' || status === 'unchanged') {
            acknowledged.add(key)
          } else {
            denied = status === 'denied'
            break
          }
        }
      }
    } finally {
      running = false
    }
  }

  function changed() {
    if (closed || denied || typeof offer !== 'function') return
    pending = true
    if (!running) {
      running = true
      queueMicrotask(() => { void drain() })
    }
  }

  function ready() {
    controller.abort()
    controller = new AbortController()
    host = win.__TARELKA_HOST__
    offer = host?.offerJournalObservation
    acknowledged.clear()
    denied = false
    changed()
  }

  win.addEventListener(PROVIDER_READY_EVENT, ready)
  changed()
  return {
    changed,
    close() {
      closed = true
      controller.abort()
      win.removeEventListener(PROVIDER_READY_EVENT, ready)
      acknowledged.clear()
    },
  }
}
