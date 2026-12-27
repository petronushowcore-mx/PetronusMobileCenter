import type { Locale } from '@/types/nutrition'

export type MealTranscriber = (audio: Blob, locale: Locale, signal: AbortSignal) => Promise<string>
export type MealDictation = (options: { locale: Locale; signal: AbortSignal }) => Promise<string | null>

export const MAX_DICTATION_LENGTH = 1_500
const RECORDING_LIMIT_MS = 25_000
const AUDIO_LIMIT_BYTES = 3_200_000

/** Captures one short utterance. Closing the panel or changing meals releases the microphone. */
export async function recordMealSpeech(
  signal: AbortSignal,
  onRecording: (stop: () => void) => void,
): Promise<Blob> {
  const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
  try {
    signal.throwIfAborted()
    const recorder = new MediaRecorder(stream)
    const parts: Blob[] = []
    let bytes = 0

    return await new Promise<Blob>((resolve, reject) => {
      const stop = () => {
        if (recorder.state !== 'inactive') recorder.stop()
      }
      const dispose = () => {
        clearTimeout(timer)
        signal.removeEventListener('abort', abort)
      }
      const abort = () => {
        dispose()
        stop()
        reject(signal.reason)
      }
      recorder.ondataavailable = ({ data }) => {
        bytes += data.size
        if (bytes > AUDIO_LIMIT_BYTES) {
          dispose()
          stop()
          reject(new Error('Audio exceeds the dictation limit'))
          return
        }
        if (data.size) parts.push(data)
      }
      recorder.onerror = () => {
        dispose()
        reject(new Error('Microphone recording failed'))
      }
      recorder.onstop = () => {
        dispose()
        if (signal.aborted) reject(signal.reason)
        else if (!bytes || bytes > AUDIO_LIMIT_BYTES) reject(new Error('No usable audio'))
        else resolve(new Blob(parts, { type: recorder.mimeType }))
      }
      recorder.start(500)
      signal.addEventListener('abort', abort, { once: true })
      const timer = setTimeout(stop, RECORDING_LIMIT_MS)
      onRecording(stop)
    })
  } finally {
    stream.getTracks().forEach((track) => track.stop())
  }
}

export function cleanTranscript(value: unknown): string {
  if (typeof value !== 'string') throw new Error('Invalid dictation transcript')
  const text = value.trim()
  if (text.length > MAX_DICTATION_LENGTH) throw new Error('Dictation transcript is too long')
  return text
}
