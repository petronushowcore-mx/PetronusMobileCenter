function parseMl(text: string, minimum: number, maximum: number): number | null {
  const value = text.trim()
  if (!/^\d{1,5}$/u.test(value)) return null
  const ml = Number(value)
  return ml >= minimum && ml <= maximum ? ml : null
}

export const parseWaterMl = (text: string): number | null => parseMl(text, 1, 10_000)
export const parseCupMl = (text: string): number | null => parseMl(text, 50, 2_000)

/** One explicit water intake. Unrecognized words or units stay available for manual review. */
export function parseWaterSpeech(transcript: string, cupMl: number): number | null {
  const phrase = transcript.normalize('NFC').toLowerCase().trim()
    .replace(/[.!?]+$/u, '')
    .replace(/\s+/gu, ' ')
    .replace(/^(?:(?:i )?(?:drank|had) |(?:add|log) )/u, '')

  const measured = /^(\d{1,5}) ?(?:ml|millilit(?:er|re)s?) (?:(?:of )?water)$/u.exec(phrase)
  if (measured) return parseWaterMl(measured[1])

  if (parseCupMl(String(cupMl)) === null) return null
  if (/^half (?:a )?(?:mug|cup) (?:of )?water$/u.test(phrase)) return Math.round(cupMl / 2)
  if (/^(?:(?:a|one) )?(?:mug|cup) (?:of )?water$/u.test(phrase)) return cupMl
  return null
}
