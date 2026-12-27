import { useCallback, useEffect, useRef, useState } from 'react'
import type { Layout, Lesson, SessionMode, SessionResult, SessionSample } from '@/types'
import { buildSessionResult, calculateActiveMs, type KeyEntry } from '@/lib/metrics'
import { createId } from '@/lib/storage'

interface TypingOptions {
  text: string
  mode: SessionMode
  layout: Layout
  lesson?: Lesson
  onComplete?: (result: SessionResult) => void
}

interface Snapshot {
  cursor: number
  correct: number
  errors: number
  backspaces: number
  streak: number
  bestStreak: number
  activeMs: number
  started: boolean
  startedAtMs: number
  lastError: { position: number; actual: string; at: number } | null
  lastPressed: string
  errorPositions: Set<number>
}

function emptySnapshot(): Snapshot {
  return { cursor: 0, correct: 0, errors: 0, backspaces: 0, streak: 0, bestStreak: 0, activeMs: 0, started: false, startedAtMs: 0, lastError: null, lastPressed: '', errorPositions: new Set() }
}

export function useTypingEngine({ text, mode, layout, lesson, onComplete }: TypingOptions) {
  const [snapshot, setSnapshot] = useState<Snapshot>(emptySnapshot)
  const [result, setResult] = useState<SessionResult | null>(null)
  const [now, setNow] = useState(0)
  const entries = useRef<KeyEntry[]>([])
  const cursor = useRef(0)
  const correct = useRef(0)
  const errors = useRef(0)
  const backspaces = useRef(0)
  const streak = useRef(0)
  const bestStreak = useRef(0)
  const startedAt = useRef<Date | null>(null)
  const samples = useRef<SessionSample[]>([])
  const errorPositions = useRef<Set<number>>(new Set())
  const done = useRef(false)
  const id = useRef(createId())
  const onCompleteRef = useRef(onComplete)
  useEffect(() => { onCompleteRef.current = onComplete }, [onComplete])

  const sync = useCallback(() => {
    setSnapshot({
      cursor: cursor.current,
      correct: correct.current,
      errors: errors.current,
      backspaces: backspaces.current,
      streak: streak.current,
      bestStreak: bestStreak.current,
      activeMs: calculateActiveMs(entries.current.filter((entry) => !entry.backspace)),
      started: Boolean(startedAt.current),
      startedAtMs: startedAt.current?.getTime() ?? 0,
      lastError: null,
      lastPressed: '',
      errorPositions: new Set(errorPositions.current),
    })
  }, [])

  const finalize = useCallback((partial = false) => {
    if (done.current || !startedAt.current || correct.current < (partial ? 5 : text.length)) return null
    done.current = true
    const endedAt = new Date()
    const activeMs = calculateActiveMs(entries.current.filter((entry) => !entry.backspace))
    samples.current.push({ atMs: endedAt.getTime() - startedAt.current.getTime(), correctChars: correct.current, errors: errors.current, activeMs })
    const session = buildSessionResult({
      id: id.current,
      startedAt: startedAt.current,
      endedAt,
      entries: entries.current,
      correctChars: correct.current,
      errors: errors.current,
      backspaces: backspaces.current,
      bestStreak: bestStreak.current,
      mode,
      layout,
      lessonId: lesson?.id,
      lessonTitle: lesson?.title,
      level: lesson?.level ?? 0,
      samples: samples.current,
    })
    setResult(session)
    onCompleteRef.current?.(session)
    return session
  }, [layout, lesson, mode, text.length])

  useEffect(() => {
    if (result) return
    const handler = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || event.repeat || done.current) return
      const target = event.target
      if (target instanceof Element && target.matches('input, textarea, select, [contenteditable="true"]')) return
      if (event.key === 'Backspace') {
        event.preventDefault()
        if (cursor.current > 0) {
          cursor.current -= 1
          backspaces.current += 1
          entries.current.push({ at: Date.now(), expected: text[cursor.current], actual: 'Backspace', correct: true, backspace: true })
          sync()
        }
        return
      }
      if (event.key.length !== 1) return
      event.preventDefault()
      const at = Date.now()
      if (!startedAt.current) startedAt.current = new Date(at)
      const expected = text[cursor.current]
      const isCorrect = event.key === expected
      entries.current.push({ at, expected, actual: event.key, correct: isCorrect })
      if (isCorrect) {
        correct.current += 1
        cursor.current += 1
        streak.current += 1
        bestStreak.current = Math.max(bestStreak.current, streak.current)
      } else {
        errors.current += 1
        streak.current = 0
        errorPositions.current.add(cursor.current)
      }
      const lastPrintable = entries.current.filter((entry) => !entry.backspace)
      const last = lastPrintable.at(-1)
      const previous = lastPrintable.at(-2)
      const wallMs = at - (startedAt.current?.getTime() ?? at)
      const lastSampleMs = samples.current.at(-1)?.atMs ?? 0
      if (last && previous && wallMs - lastSampleMs >= 5000) {
        samples.current.push({ atMs: wallMs, correctChars: correct.current, errors: errors.current, activeMs: calculateActiveMs(lastPrintable) })
      }
      setSnapshot({
        cursor: cursor.current,
        correct: correct.current,
        errors: errors.current,
        backspaces: backspaces.current,
        streak: streak.current,
        bestStreak: bestStreak.current,
        activeMs: calculateActiveMs(lastPrintable),
        started: true,
        startedAtMs: startedAt.current.getTime(),
        lastError: isCorrect ? null : { position: cursor.current, actual: event.key, at },
        lastPressed: event.key,
        errorPositions: new Set(errorPositions.current),
      })
      setNow(at)
      if (cursor.current >= text.length) finalize()
    }
    window.addEventListener('keydown', handler)
    return () => window.removeEventListener('keydown', handler)
  }, [finalize, result, sync, text])

  useEffect(() => {
    if (!snapshot.started || result) return
    const timer = window.setInterval(() => setNow(Date.now()), 500)
    return () => window.clearInterval(timer)
  }, [result, snapshot.started])

  const restart = useCallback(() => {
    entries.current = []
    cursor.current = 0
    correct.current = 0
    errors.current = 0
    backspaces.current = 0
    streak.current = 0
    bestStreak.current = 0
    startedAt.current = null
    samples.current = []
    errorPositions.current = new Set()
    done.current = false
    id.current = createId()
    setResult(null)
    setSnapshot(emptySnapshot())
    setNow(0)
  }, [])

  const liveMinutes = Math.max(snapshot.activeMs / 60000, 1 / 60000)
  const liveWpm = snapshot.started ? Math.min(999, Math.round(snapshot.correct / 5 / liveMinutes)) : 0
  const liveAccuracy = snapshot.started ? Math.round((snapshot.correct / Math.max(1, snapshot.correct + snapshot.errors)) * 1000) / 10 : 100
  const elapsedMs = snapshot.started ? Math.max(0, now - snapshot.startedAtMs) : 0

  return { snapshot, result, restart, finish: () => finalize(true), liveWpm, liveAccuracy, elapsedMs, errorPositions: snapshot.errorPositions }
}
