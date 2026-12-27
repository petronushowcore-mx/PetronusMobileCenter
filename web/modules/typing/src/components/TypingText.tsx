import { useEffect, useRef } from 'react'

export function TypingText({ text, cursor, errorPositions, lastError }: { text: string; cursor: number; errorPositions: Set<number>; lastError: { position: number; actual: string; at: number } | null }) {
  const current = useRef<HTMLSpanElement>(null)
  useEffect(() => {
    current.current?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }, [cursor])
  return (
    <div className="typing-text" aria-label="Practice text" data-testid="typing-text" data-target={text}>
      {Array.from(text).map((char, index) => {
        const isCurrent = index === cursor
        const isDone = index < cursor
        const hasError = errorPositions.has(index) || lastError?.position === index
        return (
          <span
            key={`${index}-${char}`}
            ref={isCurrent ? current : undefined}
            className={`typing-char ${isDone ? 'is-done' : ''} ${isCurrent ? 'is-current' : ''} ${hasError ? 'has-error' : ''}`}
            aria-hidden="true"
          >
            {char === ' ' ? '\u00A0' : char}
          </span>
        )
      })}
    </div>
  )
}
