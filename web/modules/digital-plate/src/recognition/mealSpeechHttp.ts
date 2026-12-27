import { cleanTranscript, type MealTranscriber } from './mealSpeech'

const SAMPLE_RATE = 16_000
const MAX_SAMPLES = SAMPLE_RATE * 26

function monoWav(samples: Float32Array): ArrayBuffer {
  const buffer = new ArrayBuffer(44 + samples.length * 2)
  const wav = new DataView(buffer)
  const ascii = (at: number, letters: string) => {
    for (let i = 0; i < letters.length; i++) wav.setUint8(at + i, letters.charCodeAt(i))
  }
  ascii(0, 'RIFF')
  wav.setUint32(4, buffer.byteLength - 8, true)
  ascii(8, 'WAVEfmt ')
  wav.setUint32(16, 16, true)
  wav.setUint16(20, 1, true)
  wav.setUint16(22, 1, true)
  wav.setUint32(24, SAMPLE_RATE, true)
  wav.setUint32(28, SAMPLE_RATE * 2, true)
  wav.setUint16(32, 2, true)
  wav.setUint16(34, 16, true)
  ascii(36, 'data')
  wav.setUint32(40, samples.length * 2, true)
  samples.forEach((sample, index) => {
    const clamped = Math.max(-1, Math.min(1, sample))
    wav.setInt16(44 + index * 2, Math.round(clamped * (clamped < 0 ? 32768 : 32767)), true)
  })
  return buffer
}

export const transcribeLocalMealSpeech: MealTranscriber = async (audio, locale, signal) => {
  signal.throwIfAborted()
  const decoder = new OfflineAudioContext(1, 1, SAMPLE_RATE)
  const decoded = await decoder.decodeAudioData(await audio.arrayBuffer())
  signal.throwIfAborted()
  const count = Math.ceil(decoded.duration * SAMPLE_RATE)
  if (count < 1 || count > MAX_SAMPLES) throw new Error('Unsupported duration')
  const mixer = new OfflineAudioContext(1, count, SAMPLE_RATE)
  const source = mixer.createBufferSource()
  source.buffer = decoded
  source.connect(mixer.destination)
  source.start()
  const mono = await mixer.startRendering()
  signal.throwIfAborted()
  const response = await fetch('/__tarelka/transcribe', {
    method: 'POST',
    headers: { 'Content-Type': 'audio/wav', 'X-Tarelka-Locale': locale },
    body: monoWav(mono.getChannelData(0)),
    signal,
    redirect: 'error',
  })
  if (!response.ok) throw new Error('Local transcription failed')
  const value = await response.json() as { text?: unknown }
  return cleanTranscript(value.text)
}
