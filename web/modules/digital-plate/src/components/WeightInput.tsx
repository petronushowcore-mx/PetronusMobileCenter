import { useState } from 'react'
import { parseGrams } from '@/lib/nutrition'

/**
 * Text is kept locally while typing and applied on blur/Enter: clearing the field and typing 250 gives 250, not 1250.
 * Only whole grams; junk or empty input restores the last valid value.
 */
export default function WeightInput({ value, onCommit, label, id, parse = parseGrams, decimal = false, className = 'weight-text', format = String }: { value: number; onCommit: (grams: number) => void; label: string; id?: string; parse?: (text: string) => number | null; decimal?: boolean; className?: string; format?: (value: number) => string }) {
  const [draft, setDraft] = useState<string | null>(null)
  const commit = () => {
    if (draft === null) return
    const parsed = parse(draft)
    setDraft(null)
    if (parsed !== null && parsed !== value) onCommit(parsed)
  }
  return (
    <input
      id={id}
      className={className}
      type="text"
      inputMode={decimal ? 'decimal' : 'numeric'}
      pattern={decimal ? undefined : '[0-9]*'}
      autoComplete="off"
      maxLength={4}
      value={draft ?? format(value)}
      aria-label={label}
      onFocus={(event) => event.currentTarget.select()}
      onChange={(event) => setDraft(event.target.value.replace(decimal ? /[^\d.,]/g : /[^\d]/g, ''))}
      onBlur={commit}
      onKeyDown={(event) => {
        if (event.key === 'Enter') { event.preventDefault(); commit(); event.currentTarget.blur() }
        if (event.key === 'Escape') { setDraft(null) }
      }}
    />
  )
}
