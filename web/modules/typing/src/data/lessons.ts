import type { AppState, Layout, Lesson, SessionMode, SessionResult, Settings } from '@/types'
import { weakKeys } from '@/lib/analytics'

const en = (level: number, title: string, subtitle: string, keys: string, targetWpm: number, words: string[], patterns?: string[]): Lesson => ({
  id: `en-${String(level).padStart(2, '0')}`, layout: 'en', level, title, subtitle, keys, targetWpm, minAccuracy: 94, words, patterns,
})

export const lessons: Lesson[] = [

  en(1, 'Home row', 'ASDF and JKL; — your starting position', 'a s d f j k l ;', 18, ['as', 'fad', 'lad', 'salad', 'fall', 'ask', 'dad', 'flask'], ['asdf', 'jkl;', 'a; fj', 'dads lask', 'fall salad']),
  en(2, 'G and H', 'Move both index fingers inward', 'g h', 20, ['gad', 'has', 'half', 'glad', 'hash', 'flag', 'hall', 'dash']),
  en(3, 'E and R', 'Reach up without leaving the home row', 'e r', 22, ['her', 'here', 'read', 'dear', 'free', 'share', 'clear', 'heard']),
  en(4, 'T and Y', 'Build a steady alternating rhythm', 't y', 24, ['they', 'try', 'year', 'heart', 'start', 'today', 'style', 'there']),
  en(5, 'U and I', 'Right and left middle fingers', 'u i', 26, ['unit', 'quiet', 'light', 'right', 'sure', 'quite', 'fruit', 'future']),
  en(6, 'O and P', 'Train the ring and little fingers', 'o p', 28, ['open', 'people', 'group', 'hope', 'point', 'support', 'popular', 'output']),
  en(7, 'W and Q', 'Upper-left reaches and return', 'w q', 30, ['work', 'quick', 'quiet', 'world', 'request', 'equal', 'flow', 'quality']),
  en(8, 'V and B', 'Lower row with both index fingers', 'v b', 31, ['value', 'brave', 'above', 'vibe', 'better', 'verb', 'bright', 'vivid']),
  en(9, 'N and M', 'Lower-row accuracy at speed', 'n m', 32, ['name', 'many', 'moment', 'number', 'main', 'mind', 'normal', 'meaning']),
  en(10, 'C, X and Z', 'Confident little-finger movement', 'c x z', 33, ['code', 'next', 'exact', 'zoom', 'complex', 'zero', 'create', 'exercise']),
  en(11, 'Capitals & punctuation', 'Shift, period, comma and question mark', 'shift . , ?', 35, ['Hello, world.', 'How are you?', 'Practice makes progress.', 'London, England.', 'Well done!']),
  en(12, 'Numbers & flow', 'Mixed text with a controlled pace', '0 1 2 3 4 5 6 7 8 9', 40, ['In 2026, I practice for 15 minutes.', 'Speed is 40 words per minute.', 'Aim for 98% accuracy.', 'Repeat 3 sets of 5 lines.', 'Day 7: a new record.']),
]

export const arcadeWords: Record<Layout, string[]> = {
  en: ['flow', 'code', 'focus', 'speed', 'keyboard', 'orbit', 'rhythm', 'practice', 'result', 'level', 'record', 'steady', 'future', 'signal', 'rocket', 'accuracy', 'motion', 'finger', 'victory', 'cosmos', 'energy', 'typing'],
}

export function lessonsFor(layout: Layout) {
  return lessons.filter((lesson) => lesson.layout === layout).sort((a, b) => a.level - b.level)
}

export function isUnlocked(lesson: Lesson, state: AppState): boolean {
  if (lesson.level === 1) return true
  const previous = lessonsFor(lesson.layout)[lesson.level - 2]
  return Boolean(state.lessonProgress[previous.id]?.completed)
}

export function nextLesson(state: AppState, layout: Layout): Lesson {
  const values = lessonsFor(layout)
  return values.find((lesson) => isUnlocked(lesson, state) && !state.lessonProgress[lesson.id]?.completed)
    ?? [...values].reverse().find((lesson) => isUnlocked(lesson, state))
    ?? values[0]
}

function randomFrom<T>(values: T[], random: () => number): T {
  return values[Math.floor(random() * values.length)]
}

function seededRandom(seed: number) {
  return () => {
    seed |= 0
    seed = (seed + 0x6D2B79F5) | 0
    let value = Math.imul(seed ^ (seed >>> 15), 1 | seed)
    value = (value + Math.imul(value ^ (value >>> 7), 61 | value)) ^ value
    return ((value ^ (value >>> 14)) >>> 0) / 4294967296
  }
}

const lengths: Record<Settings['lessonLength'], number> = { short: 80, normal: 150, long: 230 }

export function generateLessonText(lesson: Lesson, length: Settings['lessonLength'] = 'normal', seed = Date.now()): string {
  const random = seededRandom(seed)
  const source = lesson.patterns?.length && lesson.words.length ? [...lesson.patterns, ...lesson.words] : lesson.patterns?.length ? lesson.patterns : lesson.words
  const target = lengths[length] + lesson.level * 4
  const output: string[] = []
  while (output.join(' ').length < target) output.push(randomFrom(source, random))
  return output.join(' ')
}

export function generateAdaptiveText(layout: Layout, sessions: SessionResult[], length: Settings['lessonLength'] = 'normal'): { text: string; keys: string[]; difficulty: string } {
  const weak = weakKeys(sessions.filter((session) => session.layout === layout).slice(-15), 4)
  const keys = weak.map((item) => item.key).filter((key) => key !== 'space')
  const pool = lessonsFor(layout).flatMap((lesson) => lesson.words)
  const focused = keys.length ? pool.filter((word) => keys.some((key) => word.toLocaleLowerCase().includes(key))) : []
  const source = focused.length >= 3 ? focused : pool.filter((word) => !/[0-9]/.test(word))
  const recent = sessions.filter((session) => session.layout === layout).slice(-5)
  const averageWpm = recent.length ? recent.reduce((sum, item) => sum + item.wpm, 0) / recent.length : 0
  const difficulty = averageWpm >= 40 && keys.length === 0 ? 'intensive' : keys.length ? 'focus on weak keys' : 'gentle start'
  const target = lengths[length] + (difficulty === 'intensive' ? 70 : 0)
  const random = seededRandom(Date.now())
  const output: string[] = []
  while (output.join(' ').length < target) output.push(randomFrom(source, random))
  return { text: output.join(' '), keys, difficulty }
}

export function sessionLabel(mode: SessionMode): string {
  return { lesson: 'Lesson', adaptive: 'Adaptive', orbit: 'Orbit', sprint: 'Sprint' }[mode]
}
