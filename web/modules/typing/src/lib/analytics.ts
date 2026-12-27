import type { SessionResult } from '@/types'
import { linearSlope, mergeKeyStats } from '@/lib/metrics'

export function dateKey(value: string | Date): string {
  const date = typeof value === 'string' ? new Date(value) : value
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export function aggregate(sessions: SessionResult[]) {
  const correct = sessions.reduce((sum, session) => sum + session.correctChars, 0)
  const errors = sessions.reduce((sum, session) => sum + session.errors, 0)
  const keys = sessions.reduce((sum, session) => sum + session.totalKeys, 0)
  const activeMs = sessions.reduce((sum, session) => sum + session.activeMs, 0)
  const minutes = activeMs / 60000
  return {
    sessions: sessions.length,
    correct,
    errors,
    activeMs,
    wpm: minutes > 0 ? Math.round((correct / 5 / minutes) * 10) / 10 : 0,
    cpm: minutes > 0 ? Math.round((correct / minutes) * 10) / 10 : 0,
    accuracy: keys ? Math.round((correct / keys) * 1000) / 10 : 0,
    bestStreak: sessions.reduce((best, session) => Math.max(best, session.bestStreak), 0),
  }
}

export function dailySeries(sessions: SessionResult[], days = 30) {
  const result: { date: string; label: string; wpm: number; accuracy: number; minutes: number; sessions: number }[] = []
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  for (let offset = days - 1; offset >= 0; offset -= 1) {
    const date = new Date(today)
    date.setDate(today.getDate() - offset)
    const key = dateKey(date)
    const values = sessions.filter((session) => dateKey(session.endedAt) === key)
    const summary = aggregate(values)
    result.push({
      date: key,
      label: date.toLocaleDateString('en-GB', { day: '2-digit', month: '2-digit' }),
      wpm: summary.wpm,
      accuracy: summary.accuracy,
      minutes: Math.round(summary.activeMs / 6000) / 10,
      sessions: values.length,
    })
  }
  return result
}

export function speedTrend(sessions: SessionResult[], recentCount = 0) {
  const eligible = sessions
    .filter((session) => session.activeMs >= 10000 && session.correctChars >= 20)
    .sort((a, b) => a.endedAt.localeCompare(b.endedAt))
  const selected = recentCount > 0 ? eligible.slice(-recentCount) : eligible
  if (selected.length < 2) return { wpmPerWeek: 0, confidence: 'low' as const, samples: selected.length }
  const origin = new Date(selected[0].endedAt).getTime()
  const slope = linearSlope(selected.map((session) => ({
    x: (new Date(session.endedAt).getTime() - origin) / 86400000,
    y: session.wpm,
  })))
  return {
    wpmPerWeek: Math.round(slope * 7 * 10) / 10,
    confidence: (selected.length >= 10 ? 'high' : selected.length >= 5 ? 'medium' : 'low') as 'low' | 'medium' | 'high',
    samples: selected.length,
  }
}

export function weakKeys(sessions: SessionResult[], limit = 6) {
  return Object.entries(mergeKeyStats(sessions))
    .filter(([, stat]) => stat.attempts >= 3)
    .map(([key, stat]) => ({
      key,
      attempts: stat.attempts,
      errorRate: stat.attempts ? Math.round((stat.errors / stat.attempts) * 1000) / 10 : 0,
      latencyMs: stat.latencyMs,
      score: (stat.errors / stat.attempts) * 100 + stat.latencyMs / 500,
    }))
    .sort((a, b) => b.score - a.score)
    .slice(0, limit)
}

export function practiceDayStreak(sessions: SessionResult[]): number {
  const days = new Set(sessions.map((session) => dateKey(session.endedAt)))
  let streak = 0
  const cursor = new Date()
  if (!days.has(dateKey(cursor))) cursor.setDate(cursor.getDate() - 1)
  while (days.has(dateKey(cursor))) {
    streak += 1
    cursor.setDate(cursor.getDate() - 1)
  }
  return streak
}

export function periodDelta(sessions: SessionResult[], days = 7) {
  const now = Date.now()
  const current = sessions.filter((session) => now - new Date(session.endedAt).getTime() <= days * 86400000)
  const previous = sessions.filter((session) => {
    const age = now - new Date(session.endedAt).getTime()
    return age > days * 86400000 && age <= days * 2 * 86400000
  })
  const a = aggregate(current)
  const b = aggregate(previous)
  return {
    current: a,
    previous: b,
    wpm: Math.round((a.wpm - b.wpm) * 10) / 10,
    accuracy: Math.round((a.accuracy - b.accuracy) * 10) / 10,
    minutes: Math.round((a.activeMs - b.activeMs) / 6000) / 10,
  }
}
