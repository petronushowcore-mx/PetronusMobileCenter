import { checkImage, NUTRIENT_KEYS } from './nutrition'
import { parseLabel } from './label'

const assetUrl = (path: string) => new URL(`${import.meta.env.BASE_URL}ocr/${path}`, window.location.href).href

type Language = 'eng'
type Progress = (percentage: number) => void

// Look at recognizable headings, not single letters such as a misread "g".
const labelLanguage = (text: string): Language | null => {
  const words = text.toLowerCase().match(/\p{L}+/gu) ?? []
  const en = words.some((word) => /^(?:protein|fat|carbohydrates?|carbs|nutrition|sugars?|salt|fibre|fiber|calories)$/.test(word))
  return en ? 'eng' : null
}

// An isolated "100 ml" in the nutrition heading may justify a retry if
// OCR damaged "per". Never use the hint to fill a form field.
const headingHint = (text: string) => {
  const measures = text.toLowerCase().match(/(?:^|[^\p{L}\d.,])100[ \t]*(?:ml|g)(?!\p{L})/gu)
  if (measures?.length !== 1) return null
  const heading = /^[ \t]*(?:nutrition(?:[ \t]+facts)?)[ \t]+(?:\p{L}{1,4}[ \t]+)?100[ \t]*(ml|g)[ \t]*$/imu.exec(text)
  if (!heading) return null
  return /^(ml)$/i.test(heading[1]) ? '100ml' : '100g'
}

export const recognizeLabel = async (
  file: File,
  onProgress: Progress,
  signal: AbortSignal,
  onRetry?: (language: Language) => void,
) => {
  signal.throwIfAborted()
  checkImage(file)
  const first = await readPhoto(file, ['eng'], onProgress, signal)
  signal.throwIfAborted()
  const original = parseLabel(first)
  // A second pass may lose a comparison sign and turn a bound into a number.
  if (original.uncertainEnergy || !original.missing.length || original.missing.length > 2) return first
  const basis = original.basis ?? headingHint(first)
  if (!basis) return first
  const language = labelLanguage(first)
  if (!language) return first

  // Keep the entire first draft if the second pass loses or changes any
  // measurement. In particular a missing field is different from zero.
  onRetry?.(language)
  let second: string
  try {
    second = await readPhoto(file, [language], onProgress, signal, true)
  } catch {
    signal.throwIfAborted()
    return first
  }
  signal.throwIfAborted()
  const retry = parseLabel(second)
  if (retry.basis !== basis || retry.convertedFromKj !== original.convertedFromKj
    || retry.missing.length >= original.missing.length) return first
  for (const key of NUTRIENT_KEYS) {
    if (original.found[key] !== undefined && original.found[key] !== retry.found[key]) return first
  }
  return second
}

const readPhoto = async (file: File, languages: Language[], onProgress: Progress, signal: AbortSignal, retry = false) => {
  signal.throwIfAborted()
  const { createWorker, OEM, PSM } = await import('tesseract.js')
  signal.throwIfAborted()

  // Tesseract exposes terminate() only once initialization finishes. If the
  // request is retired in the meantime, dispose of that worker on arrival.
  let rejectJob!: (reason: unknown) => void
  const interrupted = new Promise<never>((_, reject) => { rejectJob = reject })
  const cancel = () => rejectJob(signal.reason)
  signal.addEventListener('abort', cancel, { once: true })
  let retired = false
  try {
    const ready = createWorker(languages, OEM.LSTM_ONLY, {
      workerPath: assetUrl('worker.min.js'),
      corePath: assetUrl('core'),
      langPath: assetUrl('tessdata'),
      gzip: true,
      errorHandler: rejectJob,
      logger: (message) => {
        if (!retired && !signal.aborted && message.status === 'recognizing text' && Number.isFinite(message.progress)) {
          onProgress(Math.round(message.progress * 100))
        }
      },
    })
    const job = ready.then(async (worker) => {
      try {
        signal.throwIfAborted()
        if (retired) throw new Error('Recognition finished')
        // Retry with sparse text segmentation for labels with scattered text.
        if (retry && worker.setParameters) {
          await worker.setParameters({ tessedit_pageseg_mode: PSM.SPARSE_TEXT })
          signal.throwIfAborted()
        }
        const result = await Promise.race([worker.recognize(file), interrupted])
        return result.data.text
      } finally {
        await worker.terminate()
      }
    })
    return await Promise.race([job, interrupted])
  } finally {
    retired = true
    signal.removeEventListener('abort', cancel)
  }
}
